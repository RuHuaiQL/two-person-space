package com.duoledger.app.capture

import android.app.Notification
import android.content.ComponentName
import android.content.Context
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
 * 双轨听歌捕获器（运行于 :monitor 进程，无需额外权限）：
 * - 轨道 1：系统 MediaSessionManager（网易云 / 酷狗 / 酷狗概念版 / Bilibili）
 * - 轨道 2：NotificationListenerService 媒体通知栏兜底（读取 EXTRA_MEDIA_SESSION Token 或 MediaStyle 通知标题/歌手，
 *   专门解决荣耀 MagicOS 下 B 站有播控条但 getActiveSessions 拿不到或元数据缺失的问题）
 * - 严格英文词边界匹配（避免 mvp 误中 MV），去掉纯书名号直通误判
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

    private val superPositiveBiliKeywords = listOf("百万豪装录音棚", "电台")

    @Volatile
    private var started = false

    private var appContext: Context? = null
    private var mediaSessionManager: MediaSessionManager? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private val registeredControllers = LinkedHashMap<MediaController, MediaController.Callback>()

    private var debounceJob: Job? = null
    private var dwellJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var lastSent: LastSentRecord? = null

    @Volatile
    private var pendingBiliKey: String? = null

    @Volatile
    private var pendingBiliFirstSeenMs: Long = 0L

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
            dwellJob?.cancel()
            heartbeatJob?.cancel()
            pendingBiliKey = null
            pendingBiliFirstSeenMs = 0L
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

    /**
     * 当通知栏出现/更新/移除媒体播控通知（如荣耀 MagicOS 上的 B 站播控条）时触发重评估。
     */
    fun onMediaNotificationChanged(context: Context, sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        val rules = DuoLedgerApp.instance.captureRulesStore.loadCachedOrDefault().effectiveMusicRules()
        val isWatched = resolveSourceApp(pkg, rules, includeBilibili = true) != null
        val extras = sbn.notification?.extras ?: Bundle.EMPTY
        val isMediaStyle = hasMediaStyle(sbn.notification, extras)
        if (isWatched && isMediaStyle) {
            scheduleEvaluate(context.applicationContext, force = false)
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

        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            if (resolveSourceApp(pkg, rules, includeBilibili = true) == null) continue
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
                sendIdle(ctx, force = true, decisionLabel = "本地采集已关闭", debugSummary = null)
            } else {
                MonitorStateBridge.updateLocalMusic(ctx, "idle", null, null, null, "本地采集已关闭")
            }
            return
        }

        if (!LedgerNotificationListenerService.isPermissionGranted(ctx)) return

        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        val cn = ComponentName(ctx, LedgerNotificationListenerService::class.java)
        val controllers = runCatching { msm?.getActiveSessions(cn) }.getOrNull().orEmpty()
        val activeNotifs = LedgerNotificationListenerService.activeNotificationsSnapshot()

        val rules = app.captureRulesStore.loadCachedOrDefault().effectiveMusicRules()
        val includeBilibili = app.sessionStore.musicIncludeBilibili

        val debugSummary = buildDebugSummary(controllers, activeNotifs)
        val selected = selectBestTrack(ctx, controllers, activeNotifs, rules, includeBilibili)
        if (selected == null) {
            clearPendingBili()
            stopHeartbeat()
            val prev = lastSent
            if (prev != null && prev.status != "idle") {
                sendIdle(ctx, force = force, decisionLabel = "已停播", debugSummary = debugSummary)
            } else if (force) {
                MonitorStateBridge.updateLocalMusic(
                    ctx, "idle", null, null, null, "未检测到音乐播放", activeSessionsDebug = debugSummary
                )
            }
            return
        }

        // B 站专属 15 秒连续播放门槛：过滤首页/信息流随手划过的普通视频，不影响网易云/酷狗秒同步（手动“立即检测”直接跳过等待）
        val dwellSec = rules.bilibiliDwellSec.coerceIn(0, 60)
        if (selected.sourceApp == "bilibili" && selected.status == "playing" && !force && dwellSec > 0) {
            val biliKey = "${selected.sourcePackage}|${selected.title}|${selected.artist.orEmpty()}"
            val nowCheck = System.currentTimeMillis()
            val alreadyReportedSame = lastSent?.let {
                it.status == "playing" && it.sourcePackage == selected.sourcePackage &&
                    it.title == selected.title && it.artist == selected.artist
            } == true
            if (!alreadyReportedSame) {
                if (pendingBiliKey != biliKey) {
                    pendingBiliKey = biliKey
                    pendingBiliFirstSeenMs = nowCheck
                    scheduleBiliDwellCheck(ctx, dwellSec * 1000L + 300L)
                    MonitorStateBridge.updateLocalMusic(
                        context = ctx,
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
                    scheduleBiliDwellCheck(ctx, remaining + 300L)
                    return
                }
            }
        } else {
            clearPendingBili()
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
                    stopHeartbeat()
                }
                MonitorStateBridge.updateLocalMusic(
                    context = ctx,
                    status = if (res.accepted) selected.status else "idle",
                    trackTitle = selected.title,
                    artist = selected.artist,
                    sourceApp = selected.sourceApp,
                    decision = decisionLabel(res.filterDecision, res.accepted),
                    activeSessionsDebug = debugSummary
                )
            }
            .onFailure { err ->
                MonitorStateBridge.updateLocalMusic(
                    context = ctx,
                    status = selected.status,
                    trackTitle = selected.title,
                    artist = selected.artist,
                    sourceApp = selected.sourceApp,
                    decision = "上报失败：${err.message?.take(28) ?: err.javaClass.simpleName}",
                    activeSessionsDebug = debugSummary
                )
            }
    }

    private suspend fun sendIdle(ctx: Context, force: Boolean, decisionLabel: String, debugSummary: String?) {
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
                MonitorStateBridge.updateLocalMusic(
                    ctx, "idle", null, null, null, decisionLabel, activeSessionsDebug = debugSummary
                )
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

    private fun scheduleBiliDwellCheck(ctx: Context, delayMs: Long) {
        dwellJob?.cancel()
        dwellJob = scope.launch {
            delay(delayMs.coerceAtLeast(500L))
            evaluateAndReport(ctx, force = false)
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
