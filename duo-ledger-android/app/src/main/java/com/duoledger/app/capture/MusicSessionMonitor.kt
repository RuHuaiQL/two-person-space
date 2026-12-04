package com.duoledger.app.capture

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.data.MusicNowPlayingUpsert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import kotlin.math.abs

/**
 * 基于系统 MediaSessionManager 的实时听歌捕获器（运行于 :monitor 进程，无需额外权限）：
 * - 网易云 / 酷狗 / 酷狗概念版直接信任上报（filter_hint = trusted）
 * - Bilibili 走本地强正/负向快筛 + 后端灰区缓存/LLM 兜底（filter_hint = gray_zone）
 * - 900ms 防抖合并 + 3 分钟长曲心跳 + 去重节流，低耗电不刷屏
 */
object MusicSessionMonitor {

    private enum class BiliLocalDecision { TRUSTED, GRAY_ZONE, REJECT_LOCAL }

    private data class CandidateTrack(
        val status: String, // "playing" | "paused"
        val title: String,
        val artist: String?,
        val album: String?,
        val sourceApp: String,
        val sourcePackage: String,
        val durationMs: Long?,
        val positionMs: Long?,
        val artworkUrl: String?,
        val filterHint: String // "trusted" | "gray_zone"
    )

    private data class LastSentRecord(
        val status: String,
        val title: String?,
        val artist: String?,
        val sourcePackage: String?,
        val positionMs: Long?,
        val sentAtMs: Long
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val bookTitleRegex = Regex("""《[^》]{1,40}》""")
    private val artistTrackDashRegex = Regex("""^.{1,25}\s[-—–]\s.{1,40}$""")
    private val superPositiveBiliKeywords = listOf("百万豪装录音棚", "电台")

    @Volatile
    private var started = false

    private var appContext: Context? = null
    private var mediaSessionManager: MediaSessionManager? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private val registeredControllers = LinkedHashMap<MediaController, MediaController.Callback>()

    private var debounceJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var lastSent: LastSentRecord? = null

    fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!LedgerNotificationListenerService.isPermissionGranted(ctx)) return

        mainHandler.post {
            if (started) {
                refreshControllersLocked(ctx)
                scheduleEvaluate(ctx, force = false)
                return@post
            }
            runCatching {
                val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                    ?: return@post
                val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
                val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                    attachControllersLocked(ctx, controllers.orEmpty())
                    scheduleEvaluate(ctx, force = false)
                }
                msm.addOnActiveSessionsChangedListener(listener, cn, mainHandler)
                mediaSessionManager = msm
                sessionsListener = listener
                started = true
                refreshControllersLocked(ctx)
                scheduleEvaluate(ctx, force = false)
            }.onFailure { err ->
                MonitorStateBridge.appendDiagnostic(ctx, "⚠ 听歌会话监听注册失败：${err.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        mainHandler.post {
            started = false
            debounceJob?.cancel()
            heartbeatJob?.cancel()
            clearControllersLocked()
            val msm = mediaSessionManager
            val listener = sessionsListener
            if (msm != null && listener != null) {
                runCatching { msm.removeOnActiveSessionsChangedListener(listener) }
            }
            sessionsListener = null
            mediaSessionManager = null
        }
    }

    fun forceSyncNow(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        mainHandler.post {
            if (started) {
                refreshControllersLocked(ctx)
            }
            scheduleEvaluate(ctx, force = true)
        }
    }

    private fun refreshControllersLocked(ctx: Context) {
        val msm = mediaSessionManager
            ?: (ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager)
            ?: return
        val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
        val controllers = runCatching { msm.getActiveSessions(cn) }.getOrNull().orEmpty()
        attachControllersLocked(ctx, controllers)
    }

    private fun attachControllersLocked(ctx: Context, controllers: List<MediaController>) {
        clearControllersLocked()
        val rules = DuoLedgerApp.instance.captureRulesStore.loadCachedOrDefault().effectiveMusicRules()
        val watched = rules.trustedPackages.keys + rules.videoMusicPackages.keys

        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            if (pkg !in watched) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    scheduleEvaluate(ctx, force = false)
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    scheduleEvaluate(ctx, force = false)
                }

                override fun onSessionDestroyed() {
                    scheduleEvaluate(ctx, force = false)
                }
            }
            runCatching {
                controller.registerCallback(cb, mainHandler)
                registeredControllers[controller] = cb
            }
        }
    }

    private fun clearControllersLocked() {
        registeredControllers.forEach { (controller, cb) ->
            runCatching { controller.unregisterCallback(cb) }
        }
        registeredControllers.clear()
    }

    private fun scheduleEvaluate(ctx: Context, force: Boolean) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            if (!force) {
                delay(900L)
            }
            evaluateAndReport(ctx, force = force)
        }
    }

    private suspend fun evaluateAndReport(ctx: Context, force: Boolean) {
        val app = DuoLedgerApp.instance
        if (!app.sessionStore.isLoggedIn()) return

        if (!app.sessionStore.musicCaptureEnabled) {
            stopHeartbeat()
            val prev = lastSent
            if (prev != null && prev.status != "idle") {
                sendIdle(ctx, force = true, decisionLabel = "本地采集已关闭")
            } else {
                MonitorStateBridge.updateLocalMusic(ctx, "idle", null, null, null, "本地采集已关闭")
            }
            return
        }

        if (!LedgerNotificationListenerService.isPermissionGranted(ctx)) return

        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
        val controllers = runCatching { msm.getActiveSessions(cn) }.getOrNull().orEmpty()
        val rules = app.captureRulesStore.loadCachedOrDefault().effectiveMusicRules()
        val includeBilibili = app.sessionStore.musicIncludeBilibili

        val selected = selectBestTrack(controllers, rules, includeBilibili)
        if (selected == null) {
            stopHeartbeat()
            val prev = lastSent
            if (prev != null && prev.status != "idle") {
                sendIdle(ctx, force = force, decisionLabel = "已停播")
            } else if (force) {
                MonitorStateBridge.updateLocalMusic(ctx, "idle", null, null, null, "未检测到音乐播放")
            }
            return
        }

        // 去重与节流：同一首曲目状态未变、未大幅拖进度且距离上次上报不足 3 分钟时跳过重复请求
        val nowMs = System.currentTimeMillis()
        val prev = lastSent
        if (!force && prev != null &&
            prev.status == selected.status &&
            prev.title == selected.title &&
            prev.artist == selected.artist &&
            prev.sourcePackage == selected.sourcePackage &&
            (nowMs - prev.sentAtMs) < 180_000L
        ) {
            val posChangedBig = if (prev.positionMs != null && selected.positionMs != null) {
                val expectedPos = if (selected.status == "playing") {
                    prev.positionMs + (nowMs - prev.sentAtMs)
                } else {
                    prev.positionMs
                }
                abs(selected.positionMs - expectedPos) > 12_000L
            } else {
                false
            }
            if (!posChangedBig) return
        }

        val payload = MusicNowPlayingUpsert(
            status = selected.status,
            trackTitle = selected.title,
            artist = selected.artist,
            album = selected.album,
            sourceApp = selected.sourceApp,
            sourcePackage = selected.sourcePackage,
            durationMs = selected.durationMs,
            positionMs = selected.positionMs,
            artworkUrl = selected.artworkUrl,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80),
            filterHint = selected.filterHint,
            capturedAt = OffsetDateTime.now().toString()
        )

        runCatching { app.api.putMusicNowPlaying(payload) }
            .onSuccess { res ->
                if (res.accepted) {
                    lastSent = LastSentRecord(
                        status = selected.status,
                        title = selected.title,
                        artist = selected.artist,
                        sourcePackage = selected.sourcePackage,
                        positionMs = selected.positionMs,
                        sentAtMs = nowMs
                    )
                    if (selected.status == "playing") {
                        ensureHeartbeat(ctx)
                    } else {
                        stopHeartbeat()
                    }
                } else {
                    // B 站灰区被后端判定非音乐或未配 LLM：不覆盖上次有效音乐，若之前在播则转为 idle
                    stopHeartbeat()
                }
                MonitorStateBridge.updateLocalMusic(
                    context = ctx,
                    status = if (res.accepted) selected.status else "idle",
                    trackTitle = selected.title,
                    artist = selected.artist,
                    sourceApp = selected.sourceApp,
                    decision = decisionLabel(res.filterDecision, res.accepted)
                )
            }
            .onFailure { err ->
                MonitorStateBridge.updateLocalMusic(
                    context = ctx,
                    status = selected.status,
                    trackTitle = selected.title,
                    artist = selected.artist,
                    sourceApp = selected.sourceApp,
                    decision = "上报失败：${err.message?.take(28) ?: err.javaClass.simpleName}"
                )
            }
    }

    private suspend fun sendIdle(ctx: Context, force: Boolean, decisionLabel: String) {
        val nowMs = System.currentTimeMillis()
        if (!force && lastSent?.status == "idle") return
        val payload = MusicNowPlayingUpsert(
            status = "idle",
            trackTitle = null,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80),
            filterHint = "trusted",
            capturedAt = OffsetDateTime.now().toString()
        )
        runCatching { DuoLedgerApp.instance.api.putMusicNowPlaying(payload) }
            .onSuccess {
                lastSent = LastSentRecord("idle", null, null, null, null, nowMs)
                MonitorStateBridge.updateLocalMusic(ctx, "idle", null, null, null, decisionLabel)
            }
    }

    private fun ensureHeartbeat(ctx: Context) {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(180_000L)
                evaluateAndReport(ctx, force = false)
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun selectBestTrack(
        controllers: List<MediaController>,
        rules: MusicRulesConfig,
        includeBilibili: Boolean
    ): CandidateTrack? {
        val trustedPlaying = mutableListOf<CandidateTrack>()
        val videoPlaying = mutableListOf<CandidateTrack>()
        val trustedPaused = mutableListOf<CandidateTrack>()

        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            val trustedApp = rules.trustedPackages[pkg]
            val videoApp = if (includeBilibili) rules.videoMusicPackages[pkg] else null
            if (trustedApp == null && videoApp == null) continue

            val state = controller.playbackState ?: continue
            val mappedStatus = when (state.state) {
                PlaybackState.STATE_PLAYING -> "playing"
                PlaybackState.STATE_PAUSED -> "paused"
                else -> continue
            }

            val meta = controller.metadata ?: continue
            val title = (
                meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                    ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                )?.trim().orEmpty()
            if (title.isBlank()) continue

            val artist = (
                meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                    ?: meta.getString(MediaMetadata.METADATA_KEY_WRITER)
                )?.trim()?.takeIf { it.isNotEmpty() }

            val album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotEmpty() }
            val rawDuration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION)
            val durationMs = rawDuration.takeIf { it > 0L }
            val positionMs = computePositionMs(state, durationMs)
            val artworkUrl = extractHttpArtworkUrl(meta)

            if (trustedApp != null) {
                val track = CandidateTrack(
                    status = mappedStatus,
                    title = title.take(300),
                    artist = artist?.take(200),
                    album = album?.take(200),
                    sourceApp = trustedApp,
                    sourcePackage = pkg,
                    durationMs = durationMs,
                    positionMs = positionMs,
                    artworkUrl = artworkUrl,
                    filterHint = "trusted"
                )
                if (mappedStatus == "playing") trustedPlaying.add(track) else trustedPaused.add(track)
            } else if (videoApp != null && mappedStatus == "playing") {
                val decision = classifyBilibili(title, artist, durationMs, rules)
                if (decision == BiliLocalDecision.REJECT_LOCAL) continue
                videoPlaying.add(
                    CandidateTrack(
                        status = "playing",
                        title = title.take(300),
                        artist = artist?.take(200),
                        album = album?.take(200),
                        sourceApp = videoApp,
                        sourcePackage = pkg,
                        durationMs = durationMs,
                        positionMs = positionMs,
                        artworkUrl = artworkUrl,
                        filterHint = if (decision == BiliLocalDecision.TRUSTED) "trusted" else "gray_zone"
                    )
                )
            }
        }

        return trustedPlaying.firstOrNull()
            ?: videoPlaying.firstOrNull()
            ?: trustedPaused.firstOrNull()
    }

    private fun classifyBilibili(
        title: String,
        artist: String?,
        durationMs: Long?,
        rules: MusicRulesConfig
    ): BiliLocalDecision {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return BiliLocalDecision.REJECT_LOCAL

        if (durationMs != null && durationMs > 0L && durationMs < rules.bilibiliMinDurationSec * 1000L) {
            return BiliLocalDecision.REJECT_LOCAL
        }

        val combined = "$cleanTitle ${artist.orEmpty()}"
        if (superPositiveBiliKeywords.any { combined.contains(it, ignoreCase = true) }) {
            return BiliLocalDecision.TRUSTED
        }

        if (!artist.isNullOrBlank() && rules.bilibiliTrustedArtists.any {
                it.isNotBlank() && artist.contains(it, ignoreCase = true)
            }
        ) {
            return BiliLocalDecision.TRUSTED
        }

        if (rules.bilibiliNegativeKeywords.any { it.isNotBlank() && combined.contains(it, ignoreCase = true) }) {
            return BiliLocalDecision.REJECT_LOCAL
        }

        if (rules.bilibiliPositiveKeywords.any { it.isNotBlank() && cleanTitle.contains(it, ignoreCase = true) }) {
            return BiliLocalDecision.TRUSTED
        }

        if (bookTitleRegex.containsMatchIn(cleanTitle) || artistTrackDashRegex.matches(cleanTitle)) {
            return BiliLocalDecision.TRUSTED
        }

        return BiliLocalDecision.GRAY_ZONE
    }

    private fun computePositionMs(state: PlaybackState, durationMs: Long?): Long? {
        val base = state.position
        if (base < 0L) return null
        val adjusted = if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0L) {
            val elapsed = (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
            val speed = if (state.playbackSpeed > 0f) state.playbackSpeed else 1f
            base + (elapsed * speed).toLong()
        } else {
            base
        }
        return if (durationMs != null && durationMs > 0L) {
            adjusted.coerceIn(0L, durationMs)
        } else {
            adjusted.coerceAtLeast(0L)
        }
    }

    private fun extractHttpArtworkUrl(meta: MediaMetadata): String? {
        val candidates = listOf(
            meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
            meta.getString(MediaMetadata.METADATA_KEY_ART_URI),
            meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        )
        return candidates.firstOrNull {
            !it.isNullOrBlank() && (it.startsWith("http://") || it.startsWith("https://"))
        }?.take(1000)
    }

    private fun decisionLabel(decision: String, accepted: Boolean): String = when (decision) {
        "trusted" -> "已同步（直通放行）"
        "cache_music" -> "已同步（B站缓存命中·音乐）"
        "llm_music" -> "已同步（B站AI判定·音乐）"
        "cache_non_music" -> "已忽略（B站缓存·非音乐）"
        "llm_non_music" -> "已忽略（B站AI判定·非音乐）"
        "ignored_no_llm" -> "B站灰区已忽略（未配LLM或超时）"
        "idle" -> "已同步（停播）"
        else -> if (accepted) "已同步 ($decision)" else "已忽略 ($decision)"
    }
}
