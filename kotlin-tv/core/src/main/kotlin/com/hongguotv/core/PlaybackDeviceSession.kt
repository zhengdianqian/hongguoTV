// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import okhttp3.CookieJar
import okhttp3.OkHttpClient

class PlaybackDeviceRegistrationException(cause: Throwable? = null) :
    IOException("播放设备注册失败，请稍后重试", cause)

/** 已注册设备身份。上游给每个 device_id 单独下发 `x-tt-token`，缺它取流会得到 200+空包。 */
data class PlaybackIdentity(
    val deviceId: String,
    val installId: String,
    val deviceToken: String,
    val cookies: Map<String, String>,
    val cdid: String,
    val savedAt: Long,
)

/** 跨启动复用注册身份，避免每次冷启动都去注册而触发上游配额。 */
interface PlaybackIdentityStore {
    fun load(): PlaybackIdentity?

    fun save(identity: PlaybackIdentity)
}

/** Anonymous playback identity. Register once, then keep the same identity across repositories. */
class PlaybackDeviceSession(
    private val register: (OkHttpClient) -> DeviceRegister.Registered? = { http ->
        val request = DeviceRegister.request(VendorConstants.device)
        // Registration has no account cookies. Cancellation belongs to the requesting work scope.
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
        RequestScope.execute(transport.newCall(request)) { response ->
            if (!response.isSuccessful) throw ContentHttpException(response.code)
            val text = try { cloudResponse(response) } catch (empty: EmptyAccountResponseException) {
                throw EmptyPlaybackResponseException("register-empty ${empty.detail}")
            }
            DeviceRegister.parse(text, response.headers("Set-Cookie"))
        }
    }
) {
    companion object {
        val shared = PlaybackDeviceSession()
        private const val EMPTY_MODEL_PREFETCH_PAUSE_MILLIS = 5_000L
        private val EMPTY_MODEL_RECOVERY_COOLDOWN_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
        /**
         * 注册成功不代表身份可用：上游偶尔下发没有 `device_token` 或取流全空的设备。
         * 连续换号上限按进程计算，成功播放后清零，避免无限注册触发配额。
         */
        private const val MAX_EMPTY_MODEL_ROTATIONS = 3
        /** 已注册设备可直接复用；上游只按设备配额限制注册，不限制已有设备的取流。 */
        private const val IDENTITY_TTL_MILLIS = 7L * 24 * 60 * 60 * 1000
        private val COOKIE_KEYS = setOf("install_id", "ttreq", "store-region", "store-region-src")
    }

    internal data class Profile(
        val values: Map<String, String>,
        val cookie: String,
        val routes: PlaybackRoutes = PlaybackRoutes(),
        /** 从磁盘恢复的身份：首次取流失败允许直接换新设备，否则会一直卡在旧身份上。 */
        val restored: Boolean = false,
        /** 任意一次成功取流都说明当前身份可用，重置连续换号额度。 */
        private val onPlayable: () -> Unit = {},
    ) {
        private var playbackSigner: Signer? = null
        private var recommendationSigner: Signer? = null
        private data class Model(val entry: org.json.JSONObject, val owner: Any, val savedAt: Long)
        private val models = linkedMapOf<String, Model>()
        // Background prefetch reads only the primary model endpoint.
        @Volatile private var emptyPrimaryModelAt: Long? = null
        @Volatile var hasPlayableModel: Boolean = false
            private set

        fun recordPlayableModel() {
            hasPlayableModel = true
            onPlayable()
        }

        fun recordEmptyPrimaryModel(now: Long) { emptyPrimaryModelAt = now }

        fun recordPlayablePrimaryModel() { emptyPrimaryModelAt = null }

        fun shouldDeferPlaybackPrefetch(now: Long): Boolean =
            emptyPrimaryModelAt?.let { now - it in 0 until EMPTY_MODEL_PREFETCH_PAUSE_MILLIS } == true

        // 首页进入全集可一次性交接刚取得的模型；同仓库主动重试始终重新读取，不复用旧地址。
        @Synchronized
        fun takeModel(id: String, owner: Any, now: Long): org.json.JSONObject? {
            models.entries.removeAll { now - it.value.savedAt !in 0..15_000 }
            val model = models.remove(id) ?: return null
            return if (model.owner === owner) null else org.json.JSONObject(model.entry.toString())
        }

        @Synchronized
        fun offerModel(id: String, entry: org.json.JSONObject, owner: Any, now: Long) {
            val encoded = entry.toString()
            if (encoded.toByteArray(Charsets.UTF_8).size > 256 * 1024) return
            models.entries.removeAll { now - it.value.savedAt !in 0..15_000 }
            models[id] = Model(org.json.JSONObject(encoded), owner, now)
            while (models.size > 6) models.remove(models.keys.first())
        }


        // 同一注册会话的进程 nonce 与启动时间保持一致，跨仓库实例也不重新生成。
        @Synchronized
        fun signer(clock: () -> Long, values: Map<String, String>): Signer =
            playbackSigner ?: Signer(clock, values).also { playbackSigner = it }

        // 推荐使用另一版本请求上下文，不能借用已绑定播放器版本的签名器。
        @Synchronized
        fun recommendationSigner(clock: () -> Long, values: Map<String, String>): Signer =
            recommendationSigner ?: Signer(clock, values).also { recommendationSigner = it }
    }

    private var cdid = UUID.randomUUID().toString()
    @Volatile private var ready: Profile? = null
    @Volatile private var identityStore: PlaybackIdentityStore? = null
    private var emptyModelRecoveryAt: Long? = null
    private val emptyModelRotations = java.util.concurrent.atomic.AtomicInteger(0)

    /** 由宿主在构造仓库前注入；没有存储时退回「每次启动重新注册」的旧行为。 */
    fun attachStore(store: PlaybackIdentityStore) {
        identityStore = store
    }

    @Synchronized
    internal fun profile(http: OkHttpClient): Profile {
        RequestScope.ensureActive()
        ready?.let {
            return it
        }
        restoreIdentity()?.let { restored ->
            return restored.also { ready = it }
        }
        return toProfile(registerDevice(http)).also {
            ready = it
            persist(it)
        }
    }

    private fun restoreIdentity(): Profile? {
        val saved = identityStore?.load() ?: return null
        if (saved.deviceToken.isBlank()) return null
        if (!validId.matches(saved.deviceId) || !validId.matches(saved.installId)) return null
        if (System.currentTimeMillis() - saved.savedAt !in 0..IDENTITY_TTL_MILLIS) return null
        saved.cdid.takeIf { it.isNotBlank() }?.let { cdid = it }
        return profileOf(saved.deviceId, saved.installId, saved.deviceToken, saved.cookies, restored = true)
    }

    private fun persist(profile: Profile) {
        val store = identityStore ?: return
        val values = profile.values
        val deviceId = values["device_id"] ?: return
        val installId = values["iid"] ?: return
        val token = values["device_token"] ?: return
        if (token.isBlank()) return
        val cookies =
            profile.cookie.split("; ").mapNotNull { part ->
                val at = part.indexOf('=')
                if (at <= 0) null else part.substring(0, at) to part.substring(at + 1)
            }.toMap()
        runCatching {
            store.save(PlaybackIdentity(deviceId, installId, token, cookies, cdid, System.currentTimeMillis()))
        }
    }

    internal fun shouldDeferPlaybackPrefetch(now: Long): Boolean =
        ready?.shouldDeferPlaybackPrefetch(now) == true

    @Synchronized
    internal fun existing(): Profile? = ready

    /** 未观测到结果的线路返回 null。 */
    fun routeHealthy(tag: PlaybackRouteTag): Boolean? =
        ready?.routes?.healthy(tag, System.currentTimeMillis())

    @Synchronized
    internal fun takeModel(id: String, owner: Any, now: Long) = ready?.takeModel(id, owner, now)

    /**
     * 全线路空响应后换新匿名身份。
     *
     * 空响应本身就是身份不可用的证据：全新安装也可能注册到一个没有 `device_token` 的设备，
     * 旧实现只允许「恢复身份」或「播过一集」的会话换号，导致电视直装后永久停在待检测。
     * 现在所有身份都能换号，但受进程内连续换号次数与 30 秒冷却双重限制；
     * 一旦任意身份成功取流，额度立即清零。冷却状态跨仓库实例共享。
     */
    @Synchronized
    internal fun recoverEmptyModels(
        http: OkHttpClient,
        expected: Profile,
        nowNanos: Long = System.nanoTime(),
    ): Profile? {
        RequestScope.ensureActive()
        ready?.let { if (it !== expected) return it }
        if (emptyModelRotations.get() >= MAX_EMPTY_MODEL_ROTATIONS) return null
        if (emptyModelRecoveryAt?.let { nowNanos - it < EMPTY_MODEL_RECOVERY_COOLDOWN_NANOS } == true)
            return null
        emptyModelRecoveryAt = nowNanos
        val replaced = rotate(http, expected)
        RequestScope.ensureActive()
        if (replaced) emptyModelRotations.incrementAndGet()
        return if (replaced) ready else null
    }

    /**
     * 启动后台预热：提前注册或恢复匿名身份，让首页预取和线路检测无需等用户点播。
     * 没有 `device_token` 的身份必然取流为空，因此启动时就静默换到有 token 的身份。
     * 启动最多换 [MAX_EMPTY_MODEL_ROTATIONS] 次，且不占用播放失败后的恢复额度；
     * 失败静默，后续播放仍会走常规注册流程。
     */
    fun warmUp(http: OkHttpClient): Boolean {
        var profile =
            try {
                profile(http)
            } catch (_: IOException) {
                return false
            }
        repeat(MAX_EMPTY_MODEL_ROTATIONS) {
            if (profile.values["device_token"]?.isNotBlank() == true) return true
            if (!rotate(http, profile)) return false
            profile = ready ?: return false
        }
        return profile.values["device_token"]?.isNotBlank() == true
    }

    /**
     * 在调用方的失败期限制内尝试替换匿名身份，部分历史采样有效，但不保证恢复。
     * 若其他仓库实例已替换 [expected]，直接复用替代身份，不重复注册。
     * 替代身份就绪时返回 true；失败时保留原身份。
     */
    @Synchronized
    internal fun rotate(http: OkHttpClient, expected: Profile? = null): Boolean {
        if (Thread.currentThread().isInterrupted) return false
        RequestScope.ensureActive()
        // 共享会话的其他仓库实例已替换该失败身份，直接复用。
        if (expected != null && ready !== expected && ready != null) return true
        val device =
            try {
                register(http) ?: return false
            } catch (error: InterruptedIOException) {
                // 网络超时也可能使用此异常类型，不能据此把正常工作线程标为已取消。
                return false
            } catch (error: IOException) {
                return false
            }
        if (!validDevice(device)) return false
        RequestScope.ensureActive()
        adopt(device)
        return true
    }

    private fun adopt(device: DeviceRegister.Registered): Profile {
        cdid = UUID.randomUUID().toString()
        val candidate = toProfile(device)
        ready = candidate
        persist(candidate)
        return candidate
    }

    /**
     * 确认式身份恢复（对齐 aston314/hongguo-tv 的 miniReelIdentityRecovery）：
     * 候选设备必须针对触发恢复的同一个视频 ID 实际取源成功，才切换并持久化。
     * 否则保留原身份、不写盘，避免一次失败轮换把坏身份扩散到整季未看剧集。
     */
    @Synchronized
    internal fun recoverEmptyModelsVerified(
        http: OkHttpClient,
        expected: Profile,
        nowNanos: Long = System.nanoTime(),
        verify: (Profile) -> Boolean,
    ): Profile? {
        RequestScope.ensureActive()
        ready?.let { if (it !== expected) return it }
        if (emptyModelRotations.get() >= MAX_EMPTY_MODEL_ROTATIONS) return null
        if (emptyModelRecoveryAt?.let { nowNanos - it < EMPTY_MODEL_RECOVERY_COOLDOWN_NANOS } == true)
            return null
        emptyModelRecoveryAt = nowNanos
        val device = try { register(http) } catch (_: IOException) { null } ?: return null
        if (!validDevice(device)) return null
        RequestScope.ensureActive()
        val candidate = toProfile(device)
        val playable = try { verify(candidate) } catch (_: IOException) { false }
        RequestScope.ensureActive()
        emptyModelRotations.incrementAndGet()
        if (!playable) return null
        return adopt(device)
    }

    private fun registerDevice(http: OkHttpClient): DeviceRegister.Registered {
        val device =
            try {
                register(http)
            } catch (error: InterruptedIOException) {
                throw error
            } catch (error: IOException) {
                RequestScope.ensureActive()
                throw PlaybackDeviceRegistrationException(error)
            }
        RequestScope.ensureActive()
        if (device == null || !validDevice(device)) throw PlaybackDeviceRegistrationException()
        return device
    }

    private fun validDevice(device: DeviceRegister.Registered) =
        validId.matches(device.deviceId) && validId.matches(device.installId)

    private fun toProfile(device: DeviceRegister.Registered): Profile =
        profileOf(device.deviceId, device.installId, device.deviceToken, device.cookies)

    private fun profileOf(
        deviceId: String,
        installId: String,
        deviceToken: String,
        cookies: Map<String, String>,
        restored: Boolean = false,
    ): Profile =
        Profile(
            VendorConstants.device +
                mapOf(
                    "device_id" to deviceId,
                    "iid" to installId,
                    "cdid" to cdid,
                    // 真实端播放接口要求带上注册下发的 x-tt-token，缺失时上游返回 200+空包。
                    "device_token" to deviceToken,
                ),
            cookies
                .filterKeys { it in COOKIE_KEYS }
                .entries
                .joinToString("; ") { (name, value) -> "$name=$value" },
            restored = restored,
            onPlayable = { emptyModelRotations.set(0) },
        )
}

private val validId = Regex("[1-9][0-9]{0,29}")
