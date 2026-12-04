package com.duoledger.app.data

import android.content.Context
import com.duoledger.app.BuildConfig
import com.google.gson.Gson

/**
 * 跨进程安全的会话与配置存储（底层采用 SQLite WAL app_kv 表），
 * 保证主 UI 进程与独立 :monitor 监听进程实时共享登录 Token、服务器地址及保活开关。
 * 首次升级时自动从旧版 SharedPreferences 无损迁移，覆盖安装无需重新登录。
 */
class SessionStore(
    context: Context,
    private val kvStore: PendingEventStore
) {
    private val gson = Gson()

    init {
        migrateLegacyPrefsIfNeeded(context)
    }

    private fun migrateLegacyPrefsIfNeeded(context: Context) {
        if (kvStore.getKv(KEY_MIGRATED_V2) == "1") return
        val prefs = context.getSharedPreferences("duoledger_session", Context.MODE_PRIVATE)
        val batch = linkedMapOf<String, String?>(KEY_MIGRATED_V2 to "1")
        prefs.getString(KEY_BASE_URL, null)?.let { batch[KEY_BASE_URL] = it }
        prefs.getString(KEY_ACCESS_TOKEN, null)?.let { batch[KEY_ACCESS_TOKEN] = it }
        prefs.getString(KEY_REFRESH_TOKEN, null)?.let { batch[KEY_REFRESH_TOKEN] = it }
        prefs.getString(KEY_USER, null)?.let { batch[KEY_USER] = it }
        if (prefs.contains(KEY_KEEP_ALIVE)) {
            batch[KEY_KEEP_ALIVE] = if (prefs.getBoolean(KEY_KEEP_ALIVE, true)) "1" else "0"
        }
        kvStore.putKvBatch(batch)
    }

    var baseUrl: String
        get() = kvStore.getKv(KEY_BASE_URL)?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL
        set(value) {
            kvStore.putKv(KEY_BASE_URL, value.trim().trimEnd('/'))
        }

    var accessToken: String?
        get() = kvStore.getKv(KEY_ACCESS_TOKEN)
        set(value) {
            kvStore.putKv(KEY_ACCESS_TOKEN, value)
        }

    var refreshToken: String?
        get() = kvStore.getKv(KEY_REFRESH_TOKEN)
        set(value) {
            kvStore.putKv(KEY_REFRESH_TOKEN, value)
        }

    var currentUser: UserProfile?
        get() = kvStore.getKv(KEY_USER)?.let {
            runCatching { gson.fromJson(it, UserProfile::class.java) }.getOrNull()
        }
        set(value) {
            kvStore.putKv(KEY_USER, value?.let { gson.toJson(it) })
        }

    var keepAliveEnabled: Boolean
        get() = kvStore.getKv(KEY_KEEP_ALIVE)?.let { it != "0" } ?: true
        set(value) {
            kvStore.putKv(KEY_KEEP_ALIVE, if (value) "1" else "0")
        }

    var hideFromRecents: Boolean
        get() = kvStore.getKv(KEY_HIDE_RECENTS) == "1"
        set(value) {
            kvStore.putKv(KEY_HIDE_RECENTS, if (value) "1" else "0")
        }

    var musicCaptureEnabled: Boolean
        get() = kvStore.getKv(KEY_MUSIC_CAPTURE)?.let { it != "0" } ?: true
        set(value) {
            kvStore.putKv(KEY_MUSIC_CAPTURE, if (value) "1" else "0")
        }

    var musicIncludeBilibili: Boolean
        get() = kvStore.getKv(KEY_MUSIC_BILIBILI)?.let { it != "0" } ?: true
        set(value) {
            kvStore.putKv(KEY_MUSIC_BILIBILI, if (value) "1" else "0")
        }

    fun isLoggedIn(): Boolean = !accessToken.isNullOrBlank()

    fun saveTokenResponse(res: TokenResponse) {
        kvStore.putKvBatch(
            mapOf(
                KEY_ACCESS_TOKEN to res.accessToken,
                KEY_REFRESH_TOKEN to res.refreshToken,
                KEY_USER to gson.toJson(res.user)
            )
        )
    }

    fun clearSession() {
        kvStore.putKvBatch(
            mapOf(
                KEY_ACCESS_TOKEN to null,
                KEY_REFRESH_TOKEN to null,
                KEY_USER to null
            )
        )
    }

    companion object {
        val DEFAULT_BASE_URL: String = BuildConfig.DEFAULT_BASE_URL
        private const val KEY_MIGRATED_V2 = "session_migrated_v2"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_USER = "user_profile"
        private const val KEY_KEEP_ALIVE = "keep_alive_enabled"
        private const val KEY_HIDE_RECENTS = "hide_from_recents"
        private const val KEY_MUSIC_CAPTURE = "music_capture_enabled"
        private const val KEY_MUSIC_BILIBILI = "music_include_bilibili"
    }
}
