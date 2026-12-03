// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

// 固定国内 DNS：只影响本应用 OkHttp 的域名解析，任何异常都回退系统解析。

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Dns

/**
 * 用指定的国内 DNS 直接解析 A 记录，避开电视盒子本地 DNS 慢或被劫持的问题。
 *
 * 这不是系统级修改：只作用于本应用显式使用本对象作为 `Dns` 的 OkHttp 客户端。
 * 超时、报文异常、空结果一律回退 [Dns.SYSTEM]，DNS 优化绝不能成为播放失败的原因。
 */
object PinnedDns : Dns {
    private val defaults = listOf("223.5.5.5", "223.6.6.6")
    private const val TIMEOUT_MILLIS = 1500
    private const val CACHE_MILLIS = 5 * 60 * 1000L
    private const val MAX_CACHE = 256
    private const val MAX_ALIAS_CHAIN = 4
    private const val MAX_PACKET = 1500

    /** 由本地设置在启动时写入；默认关闭，未显式开启前行为与系统解析完全一致。 */
    @Volatile var enabled: Boolean = false

    @Volatile var servers: List<String> = defaults

    private data class Hit(val addresses: List<InetAddress>, val at: Long)

    private val cache = ConcurrentHashMap<String, Hit>()

    override fun lookup(hostname: String): List<InetAddress> {
        if (!enabled) return Dns.SYSTEM.lookup(hostname)
        // IP 字面量、单标签主机名与局域网名不走公共 DNS，保持系统原有语义。
        if (hostname.isIpLiteral() || hostname.isLocalName()) return Dns.SYSTEM.lookup(hostname)
        val now = System.currentTimeMillis()
        cache[hostname]?.let { hit ->
            if (now - hit.at < CACHE_MILLIS && hit.addresses.isNotEmpty()) return hit.addresses
        }
        val resolved = runCatching { resolve(hostname) }.getOrNull()
        if (resolved.isNullOrEmpty()) return Dns.SYSTEM.lookup(hostname)
        cache[hostname] = Hit(resolved, now)
        if (cache.size > MAX_CACHE) cache.keys.firstOrNull()?.let(cache::remove)
        return resolved
    }

    private data class Answer(val addresses: List<InetAddress>, val alias: String?)

    private fun resolve(hostname: String): List<InetAddress> {
        var name = hostname
        repeat(MAX_ALIAS_CHAIN) {
            val answer = query(name) ?: return emptyList()
            if (answer.addresses.isNotEmpty()) return answer.addresses
            val next = answer.alias
            if (next.isNullOrBlank() || next.equals(name, ignoreCase = true)) return emptyList()
            name = next
        }
        return emptyList()
    }

    private fun query(hostname: String): Answer? {
        val ticket = (System.nanoTime() and 0xFFFF).toInt()
        val request = buildQuery(ticket, hostname)
        for (server in servers) {
            val reply = runCatching { exchange(server, request) }.getOrNull() ?: continue
            val answer = runCatching { parse(reply, ticket) }.getOrNull() ?: continue
            if (answer.addresses.isNotEmpty() || answer.alias != null) return answer
        }
        return null
    }

    private fun exchange(server: String, request: ByteArray): ByteArray {
        val address = InetAddress.getByName(server)
        DatagramSocket().use { socket ->
            socket.soTimeout = TIMEOUT_MILLIS
            socket.send(DatagramPacket(request, request.size, address, 53))
            val buffer = ByteArray(MAX_PACKET)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            return buffer.copyOf(packet.length)
        }
    }

    private fun buildQuery(ticket: Int, hostname: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ticket ushr 8)
        out.write(ticket and 0xFF)
        out.write(0x01) // 递归查询
        out.write(0x00)
        out.write(0x00)
        out.write(0x01) // QDCOUNT = 1
        repeat(6) { out.write(0x00) } // AN/NS/AR 均为 0
        for (label in hostname.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            // 单个标签最长 63 字节；超限视为非法域名，走系统解析。
            require(bytes.size in 1..63) { "Invalid DNS label" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00)
        out.write(0x00)
        out.write(0x01) // TYPE = A
        out.write(0x00)
        out.write(0x01) // CLASS = IN
        return out.toByteArray()
    }

    private fun parse(data: ByteArray, ticket: Int): Answer? {
        if (data.size < 12) return null
        if (u16(data, 0) != ticket) return null
        val flags = u16(data, 2)
        if (flags and 0x8000 == 0) return null // 不是响应
        if (flags and 0x000F != 0) return null // rcode 非 0
        val questions = u16(data, 4)
        val answers = u16(data, 6)
        var offset = 12
        repeat(questions) {
            offset = skipName(data, offset) ?: return null
            offset += 4
        }
        val found = mutableListOf<InetAddress>()
        var alias: String? = null
        repeat(answers) {
            offset = skipName(data, offset) ?: return Answer(found, alias)
            if (offset + 10 > data.size) return Answer(found, alias)
            val type = u16(data, offset)
            val length = u16(data, offset + 8)
            val start = offset + 10
            if (start + length > data.size) return Answer(found, alias)
            if (type == 1 && length == 4) {
                found += InetAddress.getByAddress(data.copyOfRange(start, start + 4))
            } else if (type == 5) {
                alias = readName(data, start, 0) ?: alias
            }
            offset = start + length
        }
        return Answer(found, alias)
    }

    /** 跳过域名，兼容压缩指针；越界返回 null 让上层回退系统解析。 */
    private fun skipName(data: ByteArray, start: Int): Int? {
        var offset = start
        while (offset < data.size) {
            val length = data[offset].toInt() and 0xFF
            if (length == 0) return offset + 1
            if (length and 0xC0 == 0xC0) return if (offset + 1 < data.size) offset + 2 else null
            if (length > 63) return null
            offset += 1 + length
        }
        return null
    }

    private fun readName(data: ByteArray, start: Int, depth: Int): String? {
        if (depth > 8) return null
        val labels = mutableListOf<String>()
        var offset = start
        while (offset < data.size) {
            val length = data[offset].toInt() and 0xFF
            if (length == 0) return labels.joinToString(".")
            if (length and 0xC0 == 0xC0) {
                if (offset + 1 >= data.size) return null
                val pointer = ((length and 0x3F) shl 8) or (data[offset + 1].toInt() and 0xFF)
                val tail = readName(data, pointer, depth + 1) ?: return null
                if (tail.isNotEmpty()) labels += tail
                return labels.joinToString(".")
            }
            if (length > 63 || offset + 1 + length > data.size) return null
            labels += String(data, offset + 1, length, Charsets.US_ASCII)
            offset += 1 + length
        }
        return null
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun String.isIpLiteral(): Boolean =
        matches(Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")) || contains(':')

    /** 本机名与局域网名交给系统解析：公共 DNS 无法给出正确结果。 */
    private fun String.isLocalName(): Boolean =
        !contains('.') ||
            equals("localhost", ignoreCase = true) ||
            endsWith(".local", ignoreCase = true) ||
            endsWith(".localhost", ignoreCase = true)
}
