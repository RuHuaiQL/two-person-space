package com.duoledger.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.*
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.capture.CaptureFilters
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.capture.MonitorStateBridge
import com.duoledger.app.capture.MusicSessionMonitor
import com.duoledger.app.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.TimeUnit

class EventSyncManager(
    private val context: Context,
    private val store: PendingEventStore,
    private val api: DuoLedgerApi,
    private val sessionStore: SessionStore
) {
    private val flushMutex = Mutex()

    // Await the scheduler's persistence, never the network, in a broadcast receiver.
    suspend fun triggerImmediateSync() = withContext(Dispatchers.IO) {
        if (!sessionStore.isLoggedIn()) return@withContext
        val request = OneTimeWorkRequestBuilder<EventSyncWorker>()
            .setInputData(workDataOf(EventSyncWorker.KEY_TRIGGER_SOURCE to EventSyncWorker.SOURCE_IMMEDIATE))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // Appending avoids losing the final enqueue when a running worker is about to return.
        WorkManager.getInstance(context)
            .enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
            .result.get(5, TimeUnit.SECONDS)
        Unit
    }

    fun schedulePeriodicSync(): Operation {
        val request = PeriodicWorkRequestBuilder<EventSyncWorker>(15, TimeUnit.MINUTES)
            .setInputData(workDataOf(EventSyncWorker.KEY_TRIGGER_SOURCE to "periodic"))
            .build()
        return WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancel() {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(NOW)
            cancelUniqueWork(PERIODIC)
        }
    }

    data class Outcome(val uploaded: Int, val error: String? = null, val retry: Boolean = false)

    suspend fun flushQueueNow(): Outcome = withContext(Dispatchers.IO) {
        flushMutex.withLock {
            val login = sessionStore.currentSession ?: return@withLock Outcome(0, "未登录")
            val owner = login.owner
            var uploaded = 0
            var error: String? = null
            suspend fun upload(batch: List<LocalEventRecord>) {
                if (batch.isEmpty() || sessionStore.currentSession !== login) return
                currentCoroutineContext().ensureActive()
                val response = try {
                    api.postRawEventsBatch(batch.map { it.toApiPayload() }, login)
                } catch (e: ApiException) {
                    if (e.code !in setOf(400, 413, 422)) throw e
                    // Isolate malformed rows without blocking later valid payments.
                    if (batch.size > 1) {
                        upload(batch.take(batch.size / 2))
                        upload(batch.drop(batch.size / 2))
                    } else {
                        error = "有记录未通过校验"
                        store.mark(owner, batch.first().clientEventId, PendingEventStore.STATUS_REJECTED, error = "HTTP ${e.code}")
                    }
                    return
                }
                val results = response.results.associateBy { it.clientEventId }
                batch.forEach { item ->
                    val result = results[item.clientEventId] ?: throw IOException("缺少事件回执")
                    store.mark(owner, item.clientEventId, PendingEventStore.STATUS_SYNCED, result.parseStatus)
                    uploaded++
                }
            }

            repeat(10) {
                if (sessionStore.currentSession !== login) return@withLock Outcome(uploaded, "账号已切换")
                val pending = store.getUnsynced(owner)
                if (pending.isEmpty()) {
                    if (uploaded > 0) store.pruneSynced(owner)
                    return@withLock Outcome(uploaded, error)
                }
                val safe = pending.filterNot {
                    val sensitive = CaptureFilters.containsOtp(it.rawText)
                    if (sensitive) {
                        store.mark(owner, it.clientEventId, PendingEventStore.STATUS_REJECTED, error = "已拦截验证码")
                        error = "已拦截敏感记录"
                    }
                    sensitive
                }
                try {
                    upload(safe)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val code = (e as? ApiException)?.code
                    val auth = code == 401 || code == 403
                    val message = when {
                        auth -> "认证失效，请重新登录"
                        code != null -> "HTTP $code"
                        else -> "网络或响应异常"
                    }
                    safe.forEach { store.mark(owner, it.clientEventId, PendingEventStore.STATUS_FAILED, error = message) }
                    return@withLock Outcome(uploaded, message, retry = !auth)
                }
            }
            Outcome(uploaded, error, retry = store.countPending(owner) > 0)
        }
    }

    private companion object {
        const val NOW = "duoledger_sync_now"
        const val PERIODIC = "duoledger_sync_periodic"
    }
}

class EventSyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as DuoLedgerApp
        if (!app.sessionStore.isLoggedIn()) {
            // A periodic job may survive an upgrade from a signed-out v18 installation.
            app.syncManager.cancel()
            return@withContext Result.success()
        }
        val periodic = inputData.getString(KEY_TRIGGER_SOURCE) != SOURCE_IMMEDIATE
        if (periodic) {
            MonitorStateBridge.workerRan()
            LedgerNotificationListenerService.requestRecovery(applicationContext)
            if (app.sessionStore.musicCaptureEnabled && MonitorStateBridge.snapshots.value.listenerConnected) {
                MusicSessionMonitor.refresh(app)
            }
            val connectivity = app.getSystemService(ConnectivityManager::class.java)
            if (connectivity.getNetworkCapabilities(connectivity.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
                return@withContext Result.success()
            }
        }
        val result = app.syncManager.flushQueueNow()
        MonitorStateBridge.syncResult(result.uploaded, result.error)
        // Keep the watchdog cadence even when the server or network is unavailable.
        if (!periodic && result.retry && runAttemptCount < 5) Result.retry() else Result.success()
    }

    companion object {
        const val KEY_TRIGGER_SOURCE = "trigger_source"
        const val SOURCE_IMMEDIATE = "immediate"
    }
}
