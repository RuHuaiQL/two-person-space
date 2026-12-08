package com.duoledger.app.capture

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import com.duoledger.app.DuoLedgerApp
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class LocalMusicSnapshot(
    val status: String = "idle",
    val trackTitle: String = "",
    val artist: String = "",
    val sourceApp: String = "",
    val lastDecision: String = "",
    val updatedMs: Long = 0L,
    val activeSessionsDebug: String = ""
)

data class MonitorSnapshot(
    val monitorProcessAlive: Boolean,
    val listenerConnected: Boolean,
    val lastProbeSuccessMs: Long,
    val lastProbeLatencyMs: Long,
    val diagnosticLogs: List<String>,
    val recentExitReasons: List<String> = emptyList(),
    val localMusic: LocalMusicSnapshot = LocalMusicSnapshot()
)

/**
 * 主 UI 进程与独立 :monitor 监听进程之间的状态桥接层：
 * - 底层读写 SQLite WAL app_kv，跨进程强一致；
 * - 通过核对 ActivityManager 中 :monitor 存活 PID 与记录 PID，彻底避免强杀后“假绿”；
 * - 状态变更时发送仅限本包接收的显式内部广播，驱动 UI 毫秒级实时刷新。
 */
object MonitorStateBridge {
    const val ACTION_STATE_CHANGED = "com.duoledger.app.ACTION_MONITOR_STATE_CHANGED"

    private const val KEY_CONNECTED = "monitor_notif_connected"
    private const val KEY_PID = "monitor_pid"
    private const val KEY_PROBE_SUCCESS_MS = "monitor_probe_success_ms"
    private const val KEY_PROBE_LATENCY_MS = "monitor_probe_latency_ms"
    private const val KEY_DIAG_LOGS = "monitor_diag_logs"
    private const val KEY_MUSIC_STATUS = "monitor_music_status"
    private const val KEY_MUSIC_TITLE = "monitor_music_title"
    private const val KEY_MUSIC_ARTIST = "monitor_music_artist"
    private const val KEY_MUSIC_APP = "monitor_music_app"
    private const val KEY_MUSIC_DECISION = "monitor_music_decision"
    private const val KEY_MUSIC_UPDATED_MS = "monitor_music_updated_ms"
    private const val KEY_MUSIC_SESSIONS_DEBUG = "monitor_music_sessions_debug"

    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun setConnected(context: Context, connected: Boolean) {
        val store = DuoLedgerApp.instance.pendingEventStore
        store.putKvBatch(
            mapOf(
                KEY_CONNECTED to if (connected) "1" else "0",
                KEY_PID to Process.myPid().toString()
            )
        )
        notifyUi(context)
    }

    fun recordProbeSuccess(context: Context, latencyMs: Long) {
        val store = DuoLedgerApp.instance.pendingEventStore
        store.putKvBatch(
            mapOf(
                KEY_CONNECTED to "1",
                KEY_PID to Process.myPid().toString(),
                KEY_PROBE_SUCCESS_MS to System.currentTimeMillis().toString(),
                KEY_PROBE_LATENCY_MS to latencyMs.toString()
            )
        )
        notifyUi(context)
    }

    @Synchronized
    fun appendDiagnostic(context: Context, msg: String) {
        val store = DuoLedgerApp.instance.pendingEventStore
        val line = "[${LocalTime.now().format(TIME_FMT)}] $msg"
        val oldLines = store.getKv(KEY_DIAG_LOGS)
            ?.split("\n")
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val merged = (listOf(line) + oldLines).take(12).joinToString("\n")
        store.putKv(KEY_DIAG_LOGS, merged)
        notifyUi(context)
    }

    fun updateLocalMusic(
        context: Context,
        status: String,
        trackTitle: String?,
        artist: String?,
        sourceApp: String?,
        decision: String,
        activeSessionsDebug: String? = null
    ) {
        val store = DuoLedgerApp.instance.pendingEventStore
        val batch = linkedMapOf<String, String?>(
            KEY_MUSIC_STATUS to status,
            KEY_MUSIC_TITLE to (trackTitle ?: ""),
            KEY_MUSIC_ARTIST to (artist ?: ""),
            KEY_MUSIC_APP to (sourceApp ?: ""),
            KEY_MUSIC_DECISION to decision,
            KEY_MUSIC_UPDATED_MS to System.currentTimeMillis().toString()
        )
        if (activeSessionsDebug != null) {
            batch[KEY_MUSIC_SESSIONS_DEBUG] = activeSessionsDebug
        }
        store.putKvBatch(batch)
        notifyUi(context)
    }

    fun readLocalMusic(): LocalMusicSnapshot {
        val store = DuoLedgerApp.instance.pendingEventStore
        return LocalMusicSnapshot(
            status = store.getKv(KEY_MUSIC_STATUS) ?: "idle",
            trackTitle = store.getKv(KEY_MUSIC_TITLE).orEmpty(),
            artist = store.getKv(KEY_MUSIC_ARTIST).orEmpty(),
            sourceApp = store.getKv(KEY_MUSIC_APP).orEmpty(),
            lastDecision = store.getKv(KEY_MUSIC_DECISION).orEmpty(),
            updatedMs = store.getKv(KEY_MUSIC_UPDATED_MS)?.toLongOrNull() ?: 0L,
            activeSessionsDebug = store.getKv(KEY_MUSIC_SESSIONS_DEBUG).orEmpty()
        )
    }

    fun isMonitorProcessAlive(context: Context): Pair<Boolean, Int> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false to -1
        val targetName = "${context.packageName}:monitor"
        val proc = am.runningAppProcesses?.firstOrNull { it.processName == targetName }
        return if (proc != null) true to proc.pid else false to -1
    }

    fun snapshot(context: Context): MonitorSnapshot {
        val store = DuoLedgerApp.instance.pendingEventStore
        val (alive, livePid) = isMonitorProcessAlive(context)
        val savedConnected = store.getKv(KEY_CONNECTED) == "1"
        val savedPid = store.getKv(KEY_PID)?.toIntOrNull() ?: -1
        val trulyConnected = alive && savedConnected && savedPid == livePid

        val probeMs = store.getKv(KEY_PROBE_SUCCESS_MS)?.toLongOrNull() ?: 0L
        val probeLatency = store.getKv(KEY_PROBE_LATENCY_MS)?.toLongOrNull() ?: -1L
        val logs = store.getKv(KEY_DIAG_LOGS)
            ?.split("\n")
            ?.filter { it.isNotBlank() }
            .orEmpty()

        return MonitorSnapshot(
            monitorProcessAlive = alive,
            listenerConnected = trulyConnected,
            lastProbeSuccessMs = probeMs,
            lastProbeLatencyMs = probeLatency,
            diagnosticLogs = logs,
            recentExitReasons = readRecentExitReasons(context),
            localMusic = readLocalMusic()
        )
    }

    /**
     * Android 11+ 系统级进程退出原因取证（精确区分：内存不足 OOM / 用户划掉 / 系统省电查杀 / 崩溃）
     */
    fun readRecentExitReasons(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return emptyList()
            val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            val zone = ZoneId.systemDefault()
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .take(4)
                .map { info ->
                    val ts = Instant.ofEpochMilli(info.timestamp).atZone(zone).format(fmt)
                    val procTag = if (info.processName.endsWith(":monitor")) ":monitor" else "主界面"
                    val descRaw = info.description.orEmpty()
                    val isForceStop = descRaw.contains("FORCE STOP", ignoreCase = true) ||
                        descRaw.startsWith("stop ", ignoreCase = true)
                    val reasonCn = when {
                        isForceStop -> "强行停止(FORCE STOP，会清空看门狗)"
                        descRaw.contains("o-kill(40)", ignoreCase = true) -> "OPPO Athena 划卡/任务清理"
                        descRaw.contains("o-kill", ignoreCase = true) -> "OPPO Athena 后台查杀"
                        descRaw.contains("iAware", ignoreCase = true) -> "荣耀 iAware 后台清理"
                        else -> when (info.reason) {
                            ApplicationExitInfo.REASON_LOW_MEMORY -> "系统内存不足回收(LMK)"
                            ApplicationExitInfo.REASON_USER_REQUESTED -> "用户划掉/系统停止"
                            ApplicationExitInfo.REASON_USER_STOPPED -> "强行停止(USER_STOPPED，会清空看门狗)"
                            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "系统判定高耗电/资源超限查杀"
                            ApplicationExitInfo.REASON_CRASH,
                            ApplicationExitInfo.REASON_CRASH_NATIVE -> "应用崩溃"
                            ApplicationExitInfo.REASON_ANR -> "无响应(ANR)"
                            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限变更重启"
                            ApplicationExitInfo.REASON_FREEZER -> "系统冻结回收"
                            else -> "系统治理/其他(${info.reason})"
                        }
                    }
                    val desc = descRaw.takeIf { it.isNotBlank() }?.let { " · ${it.take(36)}" }.orEmpty()
                    "[$ts] [$procTag] $reasonCn$desc"
                }
        }.getOrDefault(emptyList())
    }

    private fun notifyUi(context: Context) {
        runCatching {
            val intent = Intent(ACTION_STATE_CHANGED).apply {
                setPackage(context.packageName)
            }
            context.applicationContext.sendBroadcast(intent)
        }
    }
}
