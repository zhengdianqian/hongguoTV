// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import com.hongguotv.core.PlaybackIdentity
import com.hongguotv.core.PlaybackIdentityStore
import java.io.File
import org.json.JSONObject

/**
 * 把注册下发的 device_id/install_id/device_token 落到应用私有目录。
 *
 * 上游按设备配额限制「注册」，但已有设备的取流不受限；冷启动复用同一身份可以避免
 * 反复注册触发的 200+空包。
 */
class FilePlaybackIdentityStore(private val dir: File) : PlaybackIdentityStore {
    private val file = File(dir, "playback-identity.json")

    @Synchronized
    override fun load(): PlaybackIdentity? {
        val text = runCatching { file.takeIf(File::isFile)?.readText() }.getOrNull() ?: return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val cookies = runCatching {
            json.optJSONObject("cookies")?.let { obj ->
                obj.keys().asSequence().associateWith { obj.optString(it) }
            }
        }.getOrNull().orEmpty()
        return runCatching {
            PlaybackIdentity(
                deviceId = json.getString("device_id"),
                installId = json.getString("install_id"),
                deviceToken = json.getString("device_token"),
                cookies = cookies,
                cdid = json.optString("cdid"),
                savedAt = json.optLong("saved_at"),
            )
        }.getOrNull()
    }

    @Synchronized
    override fun save(identity: PlaybackIdentity) {
        runCatching {
            if (!dir.isDirectory) dir.mkdirs()
            val cookies = JSONObject().apply {
                identity.cookies.forEach { (name, value) -> put(name, value) }
            }
            file.writeText(
                JSONObject()
                    .put("device_id", identity.deviceId)
                    .put("install_id", identity.installId)
                    .put("device_token", identity.deviceToken)
                    .put("cookies", cookies)
                    .put("cdid", identity.cdid)
                    .put("saved_at", identity.savedAt)
                    .toString()
            )
        }
    }
}
