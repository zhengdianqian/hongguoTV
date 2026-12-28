// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.net.SocketException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class MediaRecoveryRegressionTest {
    private class MemoryStore : PlaybackIdentityStore {
        var saved: PlaybackIdentity? = null
        override fun load(): PlaybackIdentity? = saved
        override fun save(identity: PlaybackIdentity) { saved = identity }
    }

    @Test
    fun verifiedIdentityRecoveryDoesNotAdoptOrPersistAnUnprovenCandidate() {
        var registrations = 0
        val session = PlaybackDeviceSession {
            registrations++
            DeviceRegister.Registered((100 + registrations).toString(), (200 + registrations).toString(), deviceToken = "test-token")
        }
        val store = MemoryStore()
        session.attachStore(store)
        val http = OkHttpClient()
        val original = session.profile(http)
        val persistedBefore = store.saved
        assertNotNull(persistedBefore)
        val start = TimeUnit.DAYS.toNanos(1)

        assertNull(session.recoverEmptyModelsVerified(http, original, start) { false })
        assertSame(original, session.existing())
        assertSame(persistedBefore, store.saved)
        assertEquals(2, registrations)

        // 冷却结束后，候选身份必须针对当前视频实际取源成功才被采纳并持久化。
        val verified = session.recoverEmptyModelsVerified(http, original, start + TimeUnit.SECONDS.toNanos(31)) { true }
        assertNotNull(verified)
        assertSame(verified, session.existing())
        assertNotSame(persistedBefore, store.saved)
        assertEquals(3, registrations)
    }

    @Test
    fun reconnectSameUrlAfterMidStreamConnectionResetWithoutBackupUrl() {
        val file = fixture()
        val rangeRequests = AtomicInteger(0)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")!!.removePrefix("bytes=")
            val parts = range.split('-')
            val start = parts[0].toInt()
            val end = minOf(file.lastIndex, parts[1].toInt())
            val isDataRange = start == file.size / 2
            val attempt = if (isDataRange) rangeRequests.incrementAndGet() else 0
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(206).message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${file.size}")
            val body = file.copyOfRange(start, end + 1).toResponseBody()
            if (isDataRange && attempt == 1) {
                val source = object : ForwardingSource(body.source()) {
                    private var thrown = false
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!thrown) {
                            thrown = true
                            throw SocketException("fixture connection reset")
                        }
                        return super.read(sink, byteCount)
                    }
                }.buffer()
                response.body(object : ResponseBody() {
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun source() = source
                }).build()
            } else response.body(body).build()
        }.build()

        RemoteVideo(http, StreamInfo("https://cdn.example.test/episode.mp4", null, "720P")).use { video ->
            video.prepare()
            video.openRead(file.size / 2L, 64).use { input ->
                assertArrayEquals(file.copyOfRange(file.size / 2, file.size / 2 + 64), input.readBytes())
            }
        }
        assertEquals(2, rangeRequests.get())
    }

    private fun fixture(): ByteArray =
        ByteArray(1024 * 1024) { (it % 239).toByte() }
            .also {
                ByteBuffer.wrap(it)
                    .putInt(8)
                    .put("ftyp".toByteArray())
                    .putInt(8)
                    .put("moov".toByteArray())
            }
}
