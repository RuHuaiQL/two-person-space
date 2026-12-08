package com.duoledger.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.capture.KeepAliveForegroundService
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.capture.MonitorStateBridge
import com.duoledger.app.data.DuoLedgerApi
import com.duoledger.app.data.PendingEventStore
import com.duoledger.app.data.SessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

class EventSyncManager(
    private val context: Context,
    private val store: PendingEventStore,
    private val api: DuoLedgerApi,
    private val sessionStore: SessionStore
) {
    private val directScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushMutex = Mutex()

    fun triggerImmediateSync() {
        // 先直接发起一次轻量协程即时上报（绕开 OPPO/荣耀省电策略对 WorkManager 的延迟），
        // 主进程再交给 WorkManager 作为断网/杀后台后的可靠兜底重试（:monitor 进程自带独立循环避免 WorkManager 跨进程锁竞争）。
        directScope.launch {
            runCatching { flushQueueNow() }
        }
        if (DuoLedgerApp.instance.isMainProcess) {
            val req = OneTimeWorkRequestBuilder<EventSyncWorker>()
                .setInputData(workDataOf(EventSyncWorker.KEY_TRIGGER_SOURCE to EventSyncWorker.SOURCE_IMMEDIATE))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("duoledger_sync_now", ExistingWorkPolicy.REPLACE, req)
        }
    }

    fun schedulePeriodicSync() {
        if (!DuoLedgerApp.instance.isMainProcess) return
        val req = PeriodicWorkRequestBuilder<EventSyncWorker>(15, TimeUnit.MINUTES)
            .setInputData(workDataOf(EventSyncWorker.KEY_TRIGGER_SOURCE to EventSyncWorker.SOURCE_PERIODIC))
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork("duoledger_sync_periodic", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    suspend fun flushQueueNow(): Pair<Int, String?> = flushMutex.withLock {
        if (!sessionStore.isLoggedIn()) return@withLock 0 to "未登录"
        val pending = store.getUnsynced(limit = 50)
        if (pending.isEmpty()) return@withLock 0 to null

        return@withLock try {
            val batchResp = api.postRawEventsBatch(pending.map { it.toApiPayload() })
            var syncedCount = 0
            for (r in batchResp.results) {
                store.markSynced(r.clientEventId, r.parseStatus)
                syncedCount++
            }
            syncedCount to null
        } catch (e: Exception) {
            val err = e.message ?: "网络同步失败"
            pending.forEach { store.markFailed(it.clientEventId, err) }
            0 to err
        }
    }
}

class EventSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = DuoLedgerApp.instance

        // 仅真正的 15 分钟周期任务才执行看门狗自愈，避免前台打开 App 触发的一次性同步冒领“15分看门狗”日志
        val isPeriodicWatchdog = inputData.getString(KEY_TRIGGER_SOURCE) != SOURCE_IMMEDIATE
        if (isPeriodicWatchdog && app.sessionStore.isLoggedIn() && app.sessionStore.keepAliveEnabled) {
            KeepAliveForegroundService.scheduleWatchdogAlarm(applicationContext)
            if (LedgerNotificationListenerService.isPermissionGranted(applicationContext) &&
                !MonitorStateBridge.snapshot(applicationContext).listenerConnected
            ) {
                MonitorStateBridge.appendDiagnostic(applicationContext, "周期看门狗检测到监听断开，正在后台同步重连…")
                LedgerNotificationListenerService.ensureReboundSuspending(
                    context = applicationContext,
                    forceToggle = false,
                    callerTag = "15分看门狗"
                )
            }
        }

        // Android's validation probes can fail even when the ledger API is reachable.
        val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
            return if (app.pendingEventStore.countPending() == 0) Result.success() else Result.retry()
        }

        val (_, error) = app.syncManager.flushQueueNow()
        return if (error == null) Result.success() else Result.retry()
    }

    companion object {
        const val KEY_TRIGGER_SOURCE = "trigger_source"
        const val SOURCE_PERIODIC = "periodic"
        const val SOURCE_IMMEDIATE = "immediate"
    }
}
