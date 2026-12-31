package com.duoledger.app.data

import android.content.Context
import com.duoledger.app.BuildConfig
import com.google.gson.Gson

// Identity is stable across a refresh, never across a logout/login, even for the same user.
class LoginSession(val owner: EventOwner)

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

    var baseUrl = kvStore.getKv(KEY_BASE_URL)?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL
        set(value) {
            val url = value.trim().trimEnd('/')
            kvStore.putKv(KEY_BASE_URL, url)
            field = url
        }

    private data class Credentials(val session: LoginSession, val user: UserProfile, val access: String, val refresh: String?)

    @Volatile private var credentials: Credentials? = run {
        val user = kvStore.getKv(KEY_USER)?.let { runCatching { gson.fromJson(it, UserProfile::class.java) }.getOrNull() }
        val token = kvStore.getKv(KEY_ACCESS_TOKEN)
        if (user == null || token.isNullOrBlank() || user.id.isNullOrBlank() || user.spaceId.isNullOrBlank()) null
        else Credentials(LoginSession(EventOwner(user.id, user.spaceId)), user, token, kvStore.getKv(KEY_REFRESH_TOKEN))
    }
    val currentUser get() = credentials?.user
    val currentSession get() = credentials?.session
    fun tokenFor(session: LoginSession) = credentials?.takeIf { it.session === session }?.access
    fun refreshFor(session: LoginSession) = credentials?.takeIf { it.session === session }?.refresh
    fun isLoggedIn() = credentials != null

    @Volatile var keepAliveEnabled = kvStore.getKv(KEY_KEEP_ALIVE) == "1"
        set(value) {
            kvStore.putKv(KEY_KEEP_ALIVE, if (value) "1" else "0")
            field = value
        }

    @Volatile var hideFromRecents = kvStore.getKv(KEY_HIDE_RECENTS) == "1"
        set(value) {
            kvStore.putKv(KEY_HIDE_RECENTS, if (value) "1" else "0")
            field = value
        }

    @Volatile var musicCaptureEnabled = kvStore.getKv(KEY_MUSIC_CAPTURE) != "0"
        set(value) {
            kvStore.putKv(KEY_MUSIC_CAPTURE, if (value) "1" else "0")
            field = value
        }

    @Volatile var musicIncludeBilibili = kvStore.getKv(KEY_MUSIC_BILIBILI) != "0"
        set(value) {
            kvStore.putKv(KEY_MUSIC_BILIBILI, if (value) "1" else "0")
            field = value
        }

    @Synchronized
    fun saveTokenResponse(res: TokenResponse, expected: LoginSession? = null): Boolean {
        val owner = EventOwner(res.user.id, res.user.spaceId)
        if (expected != null && (currentSession !== expected || expected.owner != owner)) return false
        kvStore.putKvBatch(
            mapOf(
                KEY_ACCESS_TOKEN to res.accessToken,
                KEY_REFRESH_TOKEN to res.refreshToken,
                KEY_USER to gson.toJson(res.user)
            )
        )
        credentials = Credentials(expected ?: LoginSession(owner), res.user, res.accessToken, res.refreshToken)
        return true
    }

    @Synchronized
    fun clearSession() {
        kvStore.putKvBatch(
            mapOf(
                KEY_ACCESS_TOKEN to null,
                KEY_REFRESH_TOKEN to null,
                KEY_USER to null
            )
        )
        credentials = null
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
