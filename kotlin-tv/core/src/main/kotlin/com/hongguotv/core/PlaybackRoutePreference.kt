// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

/** 播放线路代号（设置界面与日志共用，不暴露完整域名）。 */
enum class PlaybackRouteTag(val label: String) {
    AUTO("自动"),
    B("线路 B"),
    HL("线路 HL"),
    LF("线路 LF"),
    ;

    companion object {
        fun resolve(tag: PlaybackRouteTag): String? = when (tag) {
            B -> "api5-normal-sinfonlineb.fqnovel.com"
            HL -> "api5-normal-hl.fqnovel.com"
            LF -> "api5-normal-lf.fqnovel.com"
            AUTO -> null
        }
    }
}

/**
 * 全局播放线路偏好。默认 AUTO：按各线路健康度自动轮换（现状行为）。
 * 固定某条线路后，所有 PlaybackRoutes 计划只返回该线路；固定线路临时失败时
 * 仍走原有冷却与重试，但不会跳到其它线路，避免"看起来能用其实全坏了"的抖动。
 */
object PlaybackRoutePreference {
    @Volatile
    var pinned: PlaybackRouteTag = PlaybackRouteTag.AUTO

    fun host(): String? = PlaybackRouteTag.resolve(pinned)
}

/** 最近一次成功取流的预加载域名；由 App 持久化，避免每次启动都重新轮转所有线路。 */
interface PlaybackHostStore {
    fun load(): String?
    fun save(host: String)
}

object PlaybackHostMemory {
    @Volatile private var host: String? = null
    private var store: PlaybackHostStore? = null

    /** 只在接入持久化存储后生效，测试与纯 core 调用保持原有顺序。 */
    fun attachStore(store: PlaybackHostStore) {
        this.store = store
        host = store.load()?.takeIf { it in MobilePlayback.preloadHosts }
    }

    fun current(): String? = store?.let { host }

    fun remember(value: String) {
        if (store == null || value !in MobilePlayback.preloadHosts || value == host) return
        host = value
        store?.save(value)
    }

    /** 自动线路的尝试顺序：最近成功的域名优先，其余按默认顺序。 */
    internal fun automaticOrder(): List<String> =
        current()?.let { good -> listOf(good) + MobilePlayback.preloadHosts.filter { it != good } }
            ?: MobilePlayback.preloadHosts
}
