package com.duoledger.app.capture

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.data.ApiException
import com.duoledger.app.data.MusicNowPlayingUpsert
import com.duoledger.app.data.LoginSession
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.time.OffsetDateTime
import kotlin.math.abs

/** Timer jobs only signal the collector. Controller state and results stay on the main thread. */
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collector: Job? = null
    private var requests: Channel<Boolean>? = null
    private var login: LoginSession? = null

    private val superPositiveBiliKeywords = listOf("百万豪装录音棚", "电台")

    @Volatile
    private var started = false

    private var mediaSessionManager: MediaSessionManager? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var audioManager: AudioManager? = null
    private var audioCallback: AudioManager.AudioPlaybackCallback? = null
    private val registeredControllers = LinkedHashMap<MediaController, MediaController.Callback>()

    private var debounceJob: Job? = null
    private var settleJob: Job? = null
    private var dwellJob: Job? = null
    private var heartbeatJob: Job? = null
    private var retryJob: Job? = null
    private var retryCount = 0
    private var nextSendMs = 0L
    private var observedKey: TrackKey? = null
    private data class TrackKey(val pkg: String, val title: String, val artist: String?, val status: String)

    @Volatile
    private var lastSent: LastSentRecord? = null

    @Volatile
    private var pendingBiliKey: String? = null

    @Volatile
    private var pendingBiliFirstSeenMs: Long = 0L

    fun refresh(context: Context, force: Boolean = false) {
        val ctx = context.applicationContext
        scope.launch {
            val store = DuoLedgerApp.instance.sessionStore
            val session = store.currentSession
            if (session == null || !store.musicCaptureEnabled ||
                !MonitorStateBridge.snapshots.value.listenerConnected ||
                !LedgerNotificationListenerService.isPermissionGranted(ctx)) {
                val reportIdle = session != null && login === session && !store.musicCaptureEnabled && lastSent != null
                stop()
                if (reportIdle) {
                    runCatching { DuoLedgerApp.instance.api.putMusicNowPlaying(idlePayload(), session) }
                        .onFailure { if (it is CancellationException) throw it }
                }
                return@launch
            }
            if (login !== session) stop()
            if (!started) {
                login = session
                val queue = Channel<Boolean>(Channel.CONFLATED)
                requests = queue
                started = true
                collector = scope.launch {
                    for (urgent in queue) {
                        try {
                            evaluateAndReport(ctx, session, urgent)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            MonitorStateBridge.appendDiagnostic("媒体评估失败 · ${e.javaClass.simpleName}")
                        }
                    }
                }
            }
            if (sessionsListener == null) runCatching {
                val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                    ?: return@runCatching
                val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
                val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                    if (!started || login !== session) return@OnActiveSessionsChangedListener
                    attachControllersLocked(controllers.orEmpty())
                    scheduleEvaluate()
                }
                msm.addOnActiveSessionsChangedListener(listener, cn, mainHandler)
                mediaSessionManager = msm
                sessionsListener = listener
            }.onFailure { MonitorStateBridge.appendDiagnostic("媒体会话注册失败，使用通知监听") }
            if (audioCallback == null) listenForPlayback(ctx, session)
            refreshControllersLocked(ctx)
            scheduleEvaluate(force)
        }
    }

    // Playback activity is only a hint to re-read permitted sessions/notifications. Never
    // infer a title or source from the audio configuration, or send configuration data.
    private fun listenForPlayback(ctx: Context, session: LoginSession) {
        val manager = ctx.getSystemService(AudioManager::class.java) ?: return
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                if (!started || login !== session || audioCallback !== this) return
                val media = configs.any { it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA }
                if (!media && pendingBiliKey == null && lastSent?.status != "playing") return
                scheduleEvaluate()
                // Some players publish their session/metadata after audio starts.
                if (media && settleJob?.isActive != true) {
                    settleJob = scope.launch {
                        delay(4_000L)
                        refreshControllersLocked(ctx)
                        requests?.trySend(false)
                    }
                }
            }
        }
        try {
            manager.registerAudioPlaybackCallback(callback, mainHandler)
            audioManager = manager
            audioCallback = callback
        } catch (e: RuntimeException) {
            MonitorStateBridge.appendDiagnostic("播放变化通知不可用 · ${e.javaClass.simpleName}")
        }
    }

    fun stop() {
        val wasStarted = started
        started = false
        login = null
        requests?.close()
        requests = null
        collector?.cancel()
        collector = null
        debounceJob?.cancel()
        settleJob?.cancel()
        resetRetry()
        observedKey = null
        clearPendingBili()
        stopHeartbeat()
        lastSent = null
        clearControllersLocked()
        sessionsListener?.let { listener ->
            runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(listener) }
        }
        sessionsListener = null
        mediaSessionManager = null
        audioCallback?.let { cb -> runCatching { audioManager?.unregisterAudioPlaybackCallback(cb) } }
        audioCallback = null
        audioManager = null
        MonitorStateBridge.updateLocalMusic("idle", null, null, null, "监听已停止",
            fromBackground = wasStarted && !MonitorStateBridge.activityVisible)
    }

    fun onMediaNotificationChanged(sbn: StatusBarNotification) {
        val app = DuoLedgerApp.instance
        val store = app.sessionStore
        if (!store.musicCaptureEnabled || !store.isLoggedIn()) return
        if (resolveSourceApp(sbn.packageName, CaptureFilters.musicRules(), store.musicIncludeBilibili) == null) return
        if (!hasMediaStyle(sbn.notification, sbn.notification.extras ?: Bundle.EMPTY)) return
        if (started) scheduleEvaluate() else if (MonitorStateBridge.snapshots.value.listenerConnected) refresh(app)
    }

    private fun refreshControllersLocked(ctx: Context) {
        val msm = mediaSessionManager
            ?: (ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager)
            ?: return
        val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
        val controllers = runCatching { msm.getActiveSessions(cn) }.getOrNull().orEmpty()
        attachControllersLocked(controllers)
    }

    private fun attachControllersLocked(controllers: List<MediaController>) {
        clearControllersLocked()
        val rules = CaptureFilters.musicRules()

        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            if (resolveSourceApp(pkg, rules, includeBilibili = DuoLedgerApp.instance.sessionStore.musicIncludeBilibili) == null) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    scheduleEvaluate()
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    scheduleEvaluate()
                }

                override fun onSessionDestroyed() {
                    scheduleEvaluate()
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

    private fun scheduleEvaluate(force: Boolean = false) {
        if (!started) return
        // Keep the first deadline even if a player updates progress faster than 900 ms.
        if (!force && debounceJob?.isActive == true) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            if (!force) delay(900L)
            requests?.trySend(force)
        }
    }

    private fun resetRetry() {
        retryJob?.cancel()
        retryJob = null
        retryCount = 0
        nextSendMs = 0L
    }

    private fun retryAfterFailure(error: Throwable) {
        if (error is CancellationException) throw error
        val transient = when (error) {
            is ApiException -> error.code in 500..599 || error.code == 429 || error.code == 408
            else -> error is IOException
        }
        val wait = if (transient) RETRY_MS.getOrNull(retryCount) else null
        nextSendMs = SystemClock.elapsedRealtime() + (wait ?: 180_000L)
        if (wait == null) return
        retryCount++
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(wait)
            // Re-evaluate current playback rather than replaying an old payload.
            requests?.trySend(false)
        }
    }

    private suspend fun evaluateAndReport(ctx: Context, session: LoginSession, force: Boolean) {
        val app = DuoLedgerApp.instance
        if (session !== app.sessionStore.currentSession || !app.sessionStore.musicCaptureEnabled) return
        if (!LedgerNotificationListenerService.isPermissionGranted(ctx)) {
            stop()
            return
        }
        val rules = CaptureFilters.musicRules()
        val includeBilibili = app.sessionStore.musicIncludeBilibili
        val (selected, debugSummary) = withContext(Dispatchers.IO) {
            val manager = ctx.getSystemService(MediaSessionManager::class.java)
            val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
            val controllers = runCatching { manager.getActiveSessions(cn) }.getOrNull().orEmpty()
            val notifs = LedgerNotificationListenerService.activeNotificationsSnapshot()
            selectBestTrack(ctx, controllers, notifs, rules, includeBilibili) to buildDebugSummary(controllers, notifs)
        }
        if (session !== app.sessionStore.currentSession || !app.sessionStore.musicCaptureEnabled) return
        if (selected?.sourceApp == "bilibili" && !app.sessionStore.musicIncludeBilibili) return
        val key = selected?.let { TrackKey(it.sourcePackage, it.title, it.artist, it.status) }
        if (key != observedKey) {
            resetRetry()
            observedKey = key
            clearPendingBili()
        }
        if (!force && SystemClock.elapsedRealtime() < nextSendMs) return
        if (selected == null) {
            clearPendingBili()
            stopHeartbeat()
            val prev = lastSent
            if (prev != null && prev.status != "idle") {
                try {
                    sendIdle(session, force = force, decisionLabel = "已停播", debugSummary = debugSummary)
                    resetRetry()
                } catch (e: IOException) {
                    retryAfterFailure(e)
                    MonitorStateBridge.appendDiagnostic("停播上报失败 · ${e.javaClass.simpleName}")
                }
            } else {
                MonitorStateBridge.updateLocalMusic(
                    "idle", null, null, null, "未检测到音乐播放", activeSessionsDebug = debugSummary
                )
            }
            return
        }

        val dwellSec = rules.bilibiliDwellSec.coerceIn(0, 60)
        if (selected.sourceApp == "bilibili" && selected.status == "playing" && dwellSec > 0) {
            val biliKey = "${selected.sourcePackage}|${selected.title}|${selected.artist.orEmpty()}"
            val nowCheck = SystemClock.elapsedRealtime()
            val alreadyReportedSame = lastSent?.let {
                it.status == "playing" && it.sourcePackage == selected.sourcePackage &&
                    it.title == selected.title && it.artist == selected.artist
            } == true
            if (!alreadyReportedSame) {
                if (pendingBiliKey != biliKey) {
                    pendingBiliKey = biliKey
                    pendingBiliFirstSeenMs = nowCheck
                    scheduleBiliDwellCheck(dwellSec * 1000L + 300L)
                    MonitorStateBridge.updateLocalMusic(
                        status = "idle",
                        trackTitle = selected.title,
                        artist = selected.artist,
                        sourceApp = selected.sourceApp,
                        decision = "B站观察中（连续播放满 ${dwellSec}s 后上报）",
                        activeSessionsDebug = debugSummary
                    )
                    return
                }
                val elapsed = nowCheck - pendingBiliFirstSeenMs
                val remaining = dwellSec * 1000L - elapsed
                if (remaining > 0L) {
                    if (dwellJob?.isActive != true) scheduleBiliDwellCheck(remaining + 300L)
                    return
                }
            }
        }
        // 去重与节流：同一首曲目状态未变、未大幅拖进度且距离上次上报不足 3 分钟时跳过重复请求
        val nowMs = SystemClock.elapsedRealtime()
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

        val fromBackground = !MonitorStateBridge.activityVisible
        runCatching { app.api.putMusicNowPlaying(payload, session) }
            .onSuccess { res ->
                resetRetry()
                if (res.accepted) {
                    clearPendingBili()
                    lastSent = LastSentRecord(
                        status = selected.status,
                        title = selected.title,
                        artist = selected.artist,
                        sourcePackage = selected.sourcePackage,
                        positionMs = selected.positionMs,
                        sentAtMs = nowMs
                    )
                    if (selected.status == "playing") {
                        ensureHeartbeat()
                    } else {
                        stopHeartbeat()
                    }
                } else {
                    // Progress updates for the same rejected video must not flood the API.
                    nextSendMs = SystemClock.elapsedRealtime() + 180_000L
                    stopHeartbeat()
                }
                MonitorStateBridge.updateLocalMusic(
                    status = if (res.accepted) selected.status else "idle",
                    trackTitle = selected.title,
                    artist = selected.artist,
                    sourceApp = selected.sourceApp,
                    decision = decisionLabel(res.filterDecision, res.accepted),
                    activeSessionsDebug = debugSummary,
                    fromBackground = fromBackground,
                    acceptedPlay = res.accepted && selected.status == "playing"
                )
            }
            .onFailure { err ->
                retryAfterFailure(err)
                MonitorStateBridge.updateLocalMusic(
                    status = selected.status,
                    trackTitle = selected.title,
                    artist = selected.artist,
                    sourceApp = selected.sourceApp,
                    decision = "上报失败 · ${err.javaClass.simpleName}" + if (retryJob?.isActive == true) "，等待重试" else "",
                    activeSessionsDebug = debugSummary,
                    fromBackground = fromBackground
                )
            }
    }

    private fun idlePayload() = MusicNowPlayingUpsert(
        status = "idle",
        trackTitle = null,
        deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80),
        filterHint = "trusted",
        capturedAt = OffsetDateTime.now().toString()
    )

    private suspend fun sendIdle(session: LoginSession, force: Boolean, decisionLabel: String, debugSummary: String?) {
        if (!force && lastSent?.status == "idle") return
        val fromBackground = !MonitorStateBridge.activityVisible
        DuoLedgerApp.instance.api.putMusicNowPlaying(idlePayload(), session)
        lastSent = LastSentRecord("idle", null, null, null, null, SystemClock.elapsedRealtime())
        MonitorStateBridge.updateLocalMusic("idle", null, null, null, decisionLabel, debugSummary,
            fromBackground = fromBackground)
    }

    private val RETRY_MS = longArrayOf(5_000L, 15_000L, 45_000L)

    private fun ensureHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(180_000L)
                requests?.trySend(false)
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun scheduleBiliDwellCheck(delayMs: Long) {
        dwellJob?.cancel()
        dwellJob = scope.launch {
            delay(delayMs.coerceAtLeast(500L))
            dwellJob = null
            requests?.trySend(false)
        }
    }

    private fun clearPendingBili() {
        dwellJob?.cancel()
        dwellJob = null
        pendingBiliKey = null
        pendingBiliFirstSeenMs = 0L
    }

    private fun selectBestTrack(
        ctx: Context,
        controllers: List<MediaController>,
        activeNotifs: List<StatusBarNotification>,
        rules: MusicRulesConfig,
        includeBilibili: Boolean
    ): CandidateTrack? {
        val trustedPlaying = mutableListOf<CandidateTrack>()
        val videoPlaying = mutableListOf<CandidateTrack>()
        val trustedPaused = mutableListOf<CandidateTrack>()

        // 轨道 1：标准 MediaSessionManager 活跃会话
        val seenPackages = HashSet<String>()
        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            val (appName, isVideo) = resolveSourceApp(pkg, rules, includeBilibili) ?: continue
            val candidate = extractFromController(controller, pkg, appName, isVideo, rules) ?: continue
            seenPackages.add(pkg)
            classifyCandidateIntoBuckets(candidate, isVideo, trustedPlaying, videoPlaying, trustedPaused)
        }

        // 轨道 2：媒体通知栏兜底（针对荣耀 MagicOS 下 B 站有播控条但 getActiveSessions 缺失或元数据为空的情况）
        for (sbn in activeNotifs) {
            val pkg = sbn.packageName ?: continue
            if (pkg in seenPackages) continue
            val (appName, isVideo) = resolveSourceApp(pkg, rules, includeBilibili) ?: continue
            val notif = sbn.notification ?: continue
            val extras = notif.extras ?: Bundle.EMPTY
            if (!hasMediaStyle(notif, extras)) continue

            // 优先通过通知自带的 EXTRA_MEDIA_SESSION Token 直接构造 MediaController
            val token = extractMediaToken(extras)
            var candidate: CandidateTrack? = null
            if (token != null) {
                val directController = runCatching { MediaController(ctx, token) }.getOrNull()
                if (directController != null) {
                    candidate = extractFromController(directController, pkg, appName, isVideo, rules)
                }
            }
            // 若直连 Controller 依然无元数据，则回退解析 MediaStyle 通知标题与正文
            if (candidate == null) {
                candidate = extractFromMediaNotification(notif, extras, pkg, appName, isVideo, rules)
            }
            if (candidate != null) {
                seenPackages.add(pkg)
                classifyCandidateIntoBuckets(candidate, isVideo, trustedPlaying, videoPlaying, trustedPaused)
            }
        }

        return trustedPlaying.firstOrNull()
            ?: videoPlaying.firstOrNull()
            ?: trustedPaused.firstOrNull()
    }

    private fun classifyCandidateIntoBuckets(
        candidate: CandidateTrack,
        isVideo: Boolean,
        trustedPlaying: MutableList<CandidateTrack>,
        videoPlaying: MutableList<CandidateTrack>,
        trustedPaused: MutableList<CandidateTrack>
    ) {
        if (!isVideo) {
            if (candidate.status == "playing") trustedPlaying.add(candidate) else trustedPaused.add(candidate)
        } else if (candidate.status == "playing") {
            videoPlaying.add(candidate)
        }
    }

    private fun extractFromController(
        controller: MediaController,
        pkg: String,
        appName: String,
        isVideo: Boolean,
        rules: MusicRulesConfig
    ): CandidateTrack? {
        val state = controller.playbackState ?: return null
        val mappedStatus = when (state.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING -> "playing"
            PlaybackState.STATE_PAUSED -> "paused"
            else -> return null
        }

        val meta = controller.metadata ?: return null
        val title = (
            meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            )?.trim().orEmpty()
        if (title.isBlank()) return null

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

        if (!isVideo) {
            return CandidateTrack(
                status = mappedStatus,
                title = title.take(300),
                artist = artist?.take(200),
                album = album?.take(200),
                sourceApp = appName,
                sourcePackage = pkg,
                durationMs = durationMs,
                positionMs = positionMs,
                artworkUrl = artworkUrl,
                filterHint = "trusted"
            )
        }

        if (mappedStatus != "playing") return null
        val decision = classifyBilibili(title, artist, durationMs, rules)
        if (decision == BiliLocalDecision.REJECT_LOCAL) return null
        return CandidateTrack(
            status = "playing",
            title = title.take(300),
            artist = artist?.take(200),
            album = album?.take(200),
            sourceApp = appName,
            sourcePackage = pkg,
            durationMs = durationMs,
            positionMs = positionMs,
            artworkUrl = artworkUrl,
            filterHint = if (decision == BiliLocalDecision.TRUSTED) "trusted" else "gray_zone"
        )
    }

    private fun extractFromMediaNotification(
        notif: Notification,
        extras: Bundle,
        pkg: String,
        appName: String,
        isVideo: Boolean,
        rules: MusicRulesConfig
    ): CandidateTrack? {
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isBlank()) return null
        val artist = (
            extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
            )?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        // 通过通知操作按钮文案推断播放/暂停状态（包含“暂停”说明正在播放，包含“播放”说明已暂停）
        val actionTitles = notif.actions?.mapNotNull { it.title?.toString()?.lowercase() }.orEmpty()
        val mappedStatus = when {
            actionTitles.any { it.contains("暂停") || it.contains("pause") } -> "playing"
            actionTitles.any { it.contains("播放") || it.contains("play") } -> "paused"
            (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0 -> "playing"
            else -> "paused"
        }

        if (!isVideo) {
            return CandidateTrack(
                status = mappedStatus,
                title = title.take(300),
                artist = artist?.take(200),
                album = null,
                sourceApp = appName,
                sourcePackage = pkg,
                durationMs = null,
                positionMs = null,
                artworkUrl = null,
                filterHint = "trusted"
            )
        }

        if (mappedStatus != "playing") return null
        val decision = classifyBilibili(title, artist, null, rules)
        if (decision == BiliLocalDecision.REJECT_LOCAL) return null
        return CandidateTrack(
            status = "playing",
            title = title.take(300),
            artist = artist?.take(200),
            album = null,
            sourceApp = appName,
            sourcePackage = pkg,
            durationMs = null,
            positionMs = null,
            artworkUrl = null,
            filterHint = if (decision == BiliLocalDecision.TRUSTED) "trusted" else "gray_zone"
        )
    }

    private fun resolveSourceApp(
        pkg: String,
        rules: MusicRulesConfig,
        includeBilibili: Boolean
    ): Pair<String, Boolean>? {
        rules.trustedPackages[pkg]?.let { return it to false }
        if (!includeBilibili) return null
        rules.videoMusicPackages[pkg]?.let { return it to true }
        // 兼容荣耀/华为应用市场可能出现的 B 站变体包名
        if (pkg.startsWith("tv.danmaku.bili") || pkg.startsWith("com.bilibili.")) {
            return "bilibili" to true
        }
        return null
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
        if (superPositiveBiliKeywords.any { containsKeyword(combined, it) }) {
            return BiliLocalDecision.TRUSTED
        }

        if (!artist.isNullOrBlank() && rules.bilibiliTrustedArtists.any {
                it.isNotBlank() && artist.contains(it, ignoreCase = true)
            }
        ) {
            return BiliLocalDecision.TRUSTED
        }

        if (rules.bilibiliNegativeKeywords.any { containsKeyword(combined, it) }) {
            return BiliLocalDecision.REJECT_LOCAL
        }

        if (rules.bilibiliPositiveKeywords.any { containsKeyword(cleanTitle, it) }) {
            return BiliLocalDecision.TRUSTED
        }

        // 不再仅凭《...》书名号直接放行（避免美食纪录片/短剧/绘本误报），统一交由后端灰区缓存/LLM 判定
        return BiliLocalDecision.GRAY_ZONE
    }

    /**
     * 纯 ASCII 英文/数字词采用词边界匹配（避免 "MV" 误命中 "mvp"，"Live" 误命中 "delivery"）；
     * 中文关键词直接子串忽略大小写匹配。
     */
    private fun containsKeyword(text: String, keyword: String): Boolean {
        val k = keyword.trim()
        if (k.isEmpty()) return false
        val isAsciiToken = k.all { it.code < 128 && (it.isLetterOrDigit() || it == '-' || it == ' ') }
        return if (isAsciiToken) {
            Regex("""(?i)(?<![A-Za-z0-9])${Regex.escape(k)}(?![A-Za-z0-9])""").containsMatchIn(text)
        } else {
            text.contains(k, ignoreCase = true)
        }
    }

    private fun hasMediaStyle(notif: Notification?, extras: Bundle): Boolean {
        if (notif == null) return false
        if (extractMediaToken(extras) != null) return true
        val template = extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        return template.contains("MediaStyle", ignoreCase = true)
    }

    @Suppress("DEPRECATION")
    private fun extractMediaToken(extras: Bundle): MediaSession.Token? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
            } else {
                extras.getParcelable(Notification.EXTRA_MEDIA_SESSION) as? MediaSession.Token
            }
        }.getOrNull()
    }

    private fun buildDebugSummary(
        controllers: List<MediaController>,
        activeNotifs: List<StatusBarNotification>
    ): String {
        val sessText = controllers.take(4).joinToString(", ") { c ->
            val st = c.playbackState?.state ?: -1
            val hasTitle = !c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()
            "${c.packageName}(s=$st,t=${if (hasTitle) 1 else 0})"
        }.ifBlank { "无" }

        val mediaNotifs = activeNotifs.filter { sbn ->
            val n = sbn.notification
            hasMediaStyle(n, n?.extras ?: Bundle.EMPTY)
        }.take(4).joinToString(", ") { sbn ->
            val hasTok = extractMediaToken(sbn.notification?.extras ?: Bundle.EMPTY) != null
            "${sbn.packageName}(tok=${if (hasTok) 1 else 0})"
        }.ifBlank { "无" }

        return "会话: $sessText | 媒体通知: $mediaNotifs"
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
