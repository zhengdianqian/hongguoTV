// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import com.hongguotv.core.PlaybackRouteTag
import com.hongguotv.core.EgressMode

internal enum class VideoDecoderMode(val label: String) {
    AUTOMATIC("硬解优先（自动回退）"),
    COMPATIBLE_HARDWARE("尝试兼容硬解（HEVC）"),
    SOFTWARE_ONLY("强制软件解码"),
}

/** Local viewing preferences; unknown persisted values fall back to safe defaults. */
internal data class ViewingPreferences(
    val startupPage: Int = 0,
    val homeAutoplay: Boolean = true,
    val clockMode: Int = 1,
    val seasonAutoplay: Boolean = true,
    val videoDecoderMode: VideoDecoderMode = VideoDecoderMode.AUTOMATIC,
    val autoQualityDowngrade: Boolean = true,
    val portraitPlayback: Boolean = false,
    val playbackRoute: PlaybackRouteTag = PlaybackRouteTag.AUTO,
    val seriesAutoplay: Boolean = true,
    val showNetworkSpeed: Boolean = false,
    /** 固定国内 DNS（223.5.5.5 / 223.6.6.6）解析本应用的接口域名，失败自动回退系统解析。 */
    val pinnedDns: Boolean = true,
    val egressMode: EgressMode = EgressMode.AUTO,
) {
    fun initialTab(): Int = startupPage
    companion object {
        fun decode(values: Map<String, *>): ViewingPreferences {
            fun number(key: String, range: IntRange, fallback: Int) =
                (values[key] as? Int)?.takeIf { it in range } ?: fallback
            val oldDecoderMode = if (values["forceSoftwareDecoding"] == true) VideoDecoderMode.SOFTWARE_ONLY
                else VideoDecoderMode.AUTOMATIC
            val decoderMode = VideoDecoderMode.entries.firstOrNull { it.name == values["videoDecoderMode"] }
            val route = PlaybackRouteTag.entries.firstOrNull { it.name == values["playbackRouteTag"] }
                ?: PlaybackRouteTag.AUTO
            val egress = EgressMode.entries.firstOrNull { it.name == values["egressMode"] }
                ?: EgressMode.AUTO
            return ViewingPreferences(
                number("startupTab", 0..8, if (values["startupPage"] == 1) 4 else 0),
                values["homeAutoplay"] as? Boolean ?: true, number("clockMode", 0..2, 1),
                values["seasonAutoplay"] as? Boolean ?: true,
                decoderMode ?: oldDecoderMode,
                values["autoQualityDowngrade"] as? Boolean ?: true,
                values["portraitPlayback"] as? Boolean ?: false,
                route,
                values["seriesAutoplay"] as? Boolean ?: true,
                values["showNetworkSpeed"] as? Boolean ?: false,
                values["pinnedDns"] as? Boolean ?: true,
                egress,
            )
        }
    }
}
