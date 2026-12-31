package com.duoledger.app.capture

import android.app.ActivityManager
import android.content.Context
import android.app.ApplicationExitInfo
import android.os.Build
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class LocalMusicSnapshot(
    val status: String = "idle",
    val trackTitle: String = "",
    val artist: String = "",
    val sourceApp: String = "",
    val lastDecision: String = "",
    val updatedMs: Long = 0L,
    val activeSessionsDebug: String = "",
    val lastBackgroundPlay: String? = null,
    val lastBackgroundCheck: String? = null
)

data class MonitorSnapshot(
    val listenerConnected: Boolean = false,
    val foregroundRunning: Boolean = false,
    val lastProbeSuccessMs: Long = 0L,
    val lastProbeLatencyMs: Long = -1L,
    val diagnosticLogs: List<String> = emptyList(),
    val lastWorker: String = "—",
    val lastCapture: String = "—",
    val lastSync: String = "—",
    val lastError: String? = null
)

object MonitorStateBridge {
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")
    private fun now() = LocalTime.now().format(fmt)
    private val state = MutableStateFlow(MonitorSnapshot())
    val snapshots = state.asStateFlow()
    private val music = MutableStateFlow(LocalMusicSnapshot())
    val localMusic = music.asStateFlow()
    var activityVisible = false

    fun setConnected(connected: Boolean) = state.update { it.copy(listenerConnected = connected) }
    fun foreground(running: Boolean) = state.update { it.copy(foregroundRunning = running) }
    fun workerRan() = state.update { it.copy(lastWorker = now()) }
    fun captured() = state.update { it.copy(lastCapture = now()) }
    fun syncResult(count: Int, error: String?) = state.update {
        if (count == 0 && error == null) it else it.copy(lastSync = if (count > 0) now() else it.lastSync, lastError = error)
    }
    fun recordProbeSuccess(sent: Long, latencyMs: Long) = state.update {
        it.copy(lastProbeSuccessMs = sent, lastProbeLatencyMs = latencyMs)
    }
    fun appendDiagnostic(msg: String) = state.update {
        if (it.diagnosticLogs.firstOrNull()?.endsWith("] $msg") == true) it
        else it.copy(diagnosticLogs = (listOf("[${now()}] $msg") + it.diagnosticLogs).take(12))
    }
    fun clearSession() {
        music.value = LocalMusicSnapshot()
        state.update { MonitorSnapshot(listenerConnected = it.listenerConnected) }
    }
    fun updateLocalMusic(
        status: String, trackTitle: String?, artist: String?, sourceApp: String?, decision: String,
        activeSessionsDebug: String? = null,
        fromBackground: Boolean = !activityVisible,
        acceptedPlay: Boolean = false
    ) {
        val time = now()
        music.update { previous ->
            LocalMusicSnapshot(
                status, trackTitle.orEmpty(), artist.orEmpty(), sourceApp.orEmpty(),
                decision, System.currentTimeMillis(), activeSessionsDebug.orEmpty(),
                lastBackgroundPlay = if (fromBackground && acceptedPlay) time else previous.lastBackgroundPlay,
                lastBackgroundCheck = if (fromBackground) "$time · $decision" else previous.lastBackgroundCheck
            )
        }
    }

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
                    val procTag = if (info.processName.endsWith(":monitor")) "旧版监听" else "应用"
                    val description = info.description.orEmpty().take(60)
                    val reason = when (info.reason) {
                        ApplicationExitInfo.REASON_USER_REQUESTED -> "用户请求停止或移除任务"
                        ApplicationExitInfo.REASON_USER_STOPPED -> "系统用户已停止"
                        ApplicationExitInfo.REASON_LOW_MEMORY -> "系统内存不足回收(LMK)"
                        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "系统判定高耗电/资源超限查杀"
                        ApplicationExitInfo.REASON_CRASH,
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> "应用崩溃"
                        ApplicationExitInfo.REASON_ANR -> "无响应(ANR)"
                        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限变更重启"
                        ApplicationExitInfo.REASON_FREEZER -> "系统冻结回收"
                        else -> "系统治理/其他(${info.reason})"
                    }
                    "[$ts] [$procTag] $reason (${info.reason}) $description"
                }
        }.getOrDefault(emptyList())
    }
}
