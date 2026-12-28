// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class UpstreamFallbackRecoveryTest {
    private fun model(vararg ids: String) =
        """{"code":0,"data":{${ids.joinToString { """"$it":{"video_model":{"video_list":[{"codec_type":"h264","vwidth":720,"vheight":1280,"main_url":"https://example.org/video.mp4"}]}}""" }}}}"""

    private inner class Fixture {
        val requests = mutableListOf<String>()
        var registrations = 0
        var primaryBody: (String) -> String = { "" }
        val session = PlaybackDeviceSession {
            registrations++
            DeviceRegister.Registered((100 + registrations).toString(), (200 + registrations).toString(), deviceToken = "test-token")
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += "${request.url.host}${request.url.encodedPath}"
            val isLegacyLq = request.url.host == "api5-normal-lq.fqnovel.com" &&
                request.url.encodedPath == "/novel/player/multi_video_model/v1/"
            val id = request.url.queryParameter("video_id") ?: "123"
            val body = if (isLegacyLq) model("123", "124") else primaryBody(id)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(body.toResponseBody()).build()
        }.build()
        fun repository() = ContentRepository(http, playbackSession = session)
    }

    @Test
    fun recoversFromUpstreamLegacySourceAndRemembersItForTheSameSeries() {
        val fixture = Fixture()
        val first = fixture.repository().streamLadderWithUpstreamSources("123", seriesId = "season-1")
        assertEquals("https://example.org/video.mp4", first.renditions.single().url)
        assertTrue(fixture.requests.contains("api5-normal-lq.fqnovel.com/novel/player/multi_video_model/v1/"))
        assertTrue(fixture.registrations >= 1)

        fixture.requests.clear()
        val next = fixture.repository().streamLadderWithUpstreamSources("124", seriesId = "season-1")
        assertEquals("https://example.org/video.mp4", next.renditions.single().url)
        assertEquals(1, fixture.requests.count { it == "api5-normal-lq.fqnovel.com/novel/player/multi_video_model/v1/" })
    }

    @Test
    fun doesNotTouchSupplementalSourcesWhenPrimarySucceeds() {
        val fixture = Fixture().apply { primaryBody = { model(it) } }
        val ladder = fixture.repository().streamLadderWithUpstreamSources("123", seriesId = "season-1")
        assertTrue(ladder.renditions.isNotEmpty())
        assertTrue(fixture.requests.none { it.startsWith("api5-normal-lq.fqnovel.com") })
    }
}
