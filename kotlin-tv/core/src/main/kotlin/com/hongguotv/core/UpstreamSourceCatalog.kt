// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.util.concurrent.TimeUnit

/**
 * 片源目录与按系列记忆的 provider 顺序，对齐 aston314/hongguo-tv 的生产取源集合：
 * video_tab / mobile-v5 / single-registered / legacy-batch 四条协议族及其全部线上主机。
 *
 * 只保存进程内 provider 提示（无 URL、身份、Cookie 或磁盘写入），
 * 与 miniReelSourceMemory 一样用单调递增 ticket 防止旧请求的迟到结果覆盖新证据。
 */
internal enum class UpstreamProvider {
    VIDEO_TAB,
    MOBILE_V5,
    SINGLE_REGISTERED,
    LEGACY_BATCH,
}

internal data class UpstreamSource(
    val id: String,
    val provider: UpstreamProvider,
    val host: String,
    val path: String,
) {
    val tag: String get() = id
}

internal object UpstreamSourceCatalog {
    private const val TAB_PATH = "/reading/bookapi/video_tab/multi_video_model/v1/"
    private const val V5_MODEL_PATH = "/novel/player/video_model/v1/"
    private const val LEGACY_BATCH_PATH = "/novel/player/multi_video_model/v1/"

    val sources: List<UpstreamSource> = listOf(
        UpstreamSource("tab-b", UpstreamProvider.VIDEO_TAB, "api5-normal-sinfonlineb.fqnovel.com", TAB_PATH),
        UpstreamSource("v5-a", UpstreamProvider.MOBILE_V5, "api5-normal-sinfonlinea.fqnovel.com", V5_MODEL_PATH),
        UpstreamSource("v5-b", UpstreamProvider.MOBILE_V5, "api5-normal-sinfonlineb.fqnovel.com", V5_MODEL_PATH),
        UpstreamSource("single-a", UpstreamProvider.SINGLE_REGISTERED, "api5-normal-sinfonlinea.fqnovel.com", V5_MODEL_PATH),
        UpstreamSource("single-b", UpstreamProvider.SINGLE_REGISTERED, "api5-normal-sinfonlineb.fqnovel.com", V5_MODEL_PATH),
        UpstreamSource("legacy-lq", UpstreamProvider.LEGACY_BATCH, "api5-normal-lq.fqnovel.com", LEGACY_BATCH_PATH),
        UpstreamSource("legacy-b", UpstreamProvider.LEGACY_BATCH, "api5-normal-sinfonlineb.fqnovel.com", LEGACY_BATCH_PATH),
        UpstreamSource("legacy-hl", UpstreamProvider.LEGACY_BATCH, "api5-normal-hl.fqnovel.com", LEGACY_BATCH_PATH),
        UpstreamSource("tab-hl", UpstreamProvider.VIDEO_TAB, "api5-normal-hl.fqnovel.com", TAB_PATH),
        UpstreamSource("tab-lf", UpstreamProvider.VIDEO_TAB, "api5-normal-lf.fqnovel.com", TAB_PATH),
        UpstreamSource("v5-hl", UpstreamProvider.MOBILE_V5, "api5-normal-hl.fqnovel.com", V5_MODEL_PATH),
        UpstreamSource("v5-lf", UpstreamProvider.MOBILE_V5, "api5-normal-lf.fqnovel.com", V5_MODEL_PATH),
        UpstreamSource("legacy-lf", UpstreamProvider.LEGACY_BATCH, "api5-normal-lf.fqnovel.com", LEGACY_BATCH_PATH),
    )

    fun byId(id: String): UpstreamSource? = sources.firstOrNull { it.id == id }
}

/**
 * 按 (剧集所属系列, 编码模式, 清晰度) 记忆最近成功的片源 provider。
 * 同一季的未看剧集优先复用本季已验证的协议族，避免单个源的间歇空响应扩散成整季不可播。
 */
internal class UpstreamSourceMemory(
    private val nowNanos: () -> Long = System::nanoTime,
) {
    companion object {
        internal const val TTL_NANOS = 30L * 60L * 1_000_000_000L
        internal const val MAX_ENTRIES = 128
        internal fun key(seriesId: String?, codecMode: String, quality: Int): String =
            listOf(seriesId.orEmpty(), codecMode, quality.toString()).joinToString("\u0000")
    }

    internal data class Plan(val key: String, val ticket: Long, val order: List<UpstreamSource>) {
        fun observe(source: UpstreamSource, success: Boolean) {
            memory?.record(key, ticket, source, success)
        }
        internal var memory: UpstreamSourceMemory? = null
    }

    private data class Observation(val sourceId: String, val expiresAt: Long, val ticket: Long)

    private val entries = linkedMapOf<String, Observation>()
    private var ticket = 0L

    @Synchronized
    internal fun plan(key: String): Plan {
        ticket++
        val currentTicket = ticket
        val now = nowNanos()
        entries.entries.removeAll { it.value.expiresAt <= now }
        val preferred = entries[key]?.takeIf { it.ticket <= currentTicket }?.sourceId?.let(UpstreamSourceCatalog::byId)
        val order = if (preferred == null) UpstreamSourceCatalog.sources
        else listOf(preferred) + UpstreamSourceCatalog.sources.filter { it.id != preferred.id }
        return Plan(key, currentTicket, order).also { it.memory = this }
    }

    @Synchronized
    internal fun record(key: String, planTicket: Long, source: UpstreamSource, success: Boolean) {
        val existing = entries[key]
        if (existing != null && existing.ticket > planTicket) return
        if (success) {
            entries[key] = Observation(source.id, nowNanos() + TTL_NANOS, planTicket)
        } else if (existing == null || existing.sourceId == source.id) {
            // 只清除刚被证伪的偏好，不把同系列其它已验证记忆一并抹掉。
            entries.remove(key)
        }
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
    }

    @Synchronized
    internal fun clear() = entries.clear()
}
