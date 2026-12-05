// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.SharedPreferences
import com.hongguotv.core.PlaybackHostStore

/** 记住最近一次成功取流的线路，下次启动直接使用，避免每次播放都轮转一遍所有线路。 */
internal class PlaybackHostPreferences(private val preferences: SharedPreferences) : PlaybackHostStore {
    override fun load(): String? = preferences.getString(KEY, null)

    override fun save(host: String) {
        preferences.edit().putString(KEY, host).apply()
    }

    private companion object {
        const val KEY = "last_good_host"
    }
}
