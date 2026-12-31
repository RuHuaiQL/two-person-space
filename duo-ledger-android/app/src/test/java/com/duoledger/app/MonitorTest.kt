package com.duoledger.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Notification
import android.os.Looper
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.duoledger.app.capture.*
import com.duoledger.app.data.TokenResponse
import com.duoledger.app.data.LocalEventRecord
import com.duoledger.app.data.UserProfile
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DuoLedgerApp::class)
class MonitorTest {
    private val app get() = DuoLedgerApp.instance
    private val component get() = ComponentName(app, LedgerNotificationListenerService::class.java)
    private var workInitialized = false

    @After fun releaseDatabases() {
        MonitorStateBridge.activityVisible = false
        MonitorStateBridge.clearSession()
        if (workInitialized) WorkManagerTestInitHelper.closeWorkDatabase()
        app.pendingEventStore.close()
    }

    private fun login() {
        app.sessionStore.saveTokenResponse(TokenResponse("test", "refresh", "bearer", UserProfile("a", "first", "A", "space")))
        app.sessionStore.baseUrl = "http://127.0.0.1:1"
    }

    @Test fun legacyDisabledComponentReturnsToManifestDefault() {
        val pm = app.packageManager
        pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        LedgerNotificationListenerService.repairLegacyComponent(app)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getComponentEnabledSetting(component))
        repeat(3) { LedgerNotificationListenerService.requestRecovery(app) }
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getComponentEnabledSetting(component))
    }

    @Test fun inactiveStickyRestartStopsInsteadOfRunningUnpromoted() {
        val service = Robolectric.buildService(KeepAliveForegroundService::class.java).create().get()
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(MonitorStateBridge.snapshots.value.foregroundRunning)
    }

    @Test fun explicitStartUsesSpecialUseAndNotificationStopDisablesIt() {
        login()
        app.sessionStore.keepAliveEnabled = true
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationListenerAccessGranted(component, true)
        val service = Robolectric.buildService(KeepAliveForegroundService::class.java).create().get()
        assertEquals(Service.START_STICKY, service.onStartCommand(Intent(), 0, 1))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, service.foregroundServiceType)
        assertTrue(MonitorStateBridge.snapshots.value.foregroundRunning)
        val notification = shadowOf(service).lastForegroundNotification
        assertEquals("duoledger_keep_alive_v2", notification.channelId)
        assertEquals(Notification.CATEGORY_SERVICE, notification.category)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertNotNull(notification.smallIcon)
        assertNull(notification.deleteIntent)
        val stopIntent = shadowOf(notification.actions.single().actionIntent).savedIntent
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(stopIntent, 0, 2))
        assertFalse(app.sessionStore.keepAliveEnabled)
    }

    private fun channelAfterUpgrade(vararg channels: NotificationChannel): NotificationChannel {
        login()
        app.sessionStore.keepAliveEnabled = true
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationListenerAccessGranted(component, true)
        channels.forEach { manager.createNotificationChannel(it) }
        val controller = Robolectric.buildService(KeepAliveForegroundService::class.java).create()
        return try {
            val service = controller.get()
            assertEquals(Service.START_STICKY, service.onStartCommand(Intent(), 0, 1))
            val notification = shadowOf(service).lastForegroundNotification
            requireNotNull(manager.getNotificationChannel(notification.channelId))
        } finally {
            controller.destroy()
        }
    }

    @Test fun upgradeFromV161RestoresNormalImportanceWithoutAlerts() {
        val channel = channelAfterUpgrade(
            NotificationChannel("duoledger_monitor", "自动记账监测", NotificationManager.IMPORTANCE_LOW)
        )
        assertEquals("duoledger_keep_alive_v2", channel.id)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertFalse(channel.shouldShowLights())
        assertFalse(channel.canShowBadge())
    }

    @Test fun upgradeReusesV151ChannelWithoutOverwritingUserPreferences() {
        val channel = channelAfterUpgrade(
            NotificationChannel("duoledger_keep_alive_v2", "自动记账常驻监听", NotificationManager.IMPORTANCE_MIN),
            NotificationChannel("duoledger_monitor", "自动记账监测", NotificationManager.IMPORTANCE_LOW)
        )
        assertEquals("duoledger_keep_alive_v2", channel.id)
        assertEquals(NotificationManager.IMPORTANCE_MIN, channel.importance)
    }

    @Test fun blockedV161ChannelStaysBlocked() {
        val channel = channelAfterUpgrade(
            NotificationChannel("duoledger_monitor", "自动记账监测", NotificationManager.IMPORTANCE_NONE)
        )
        assertEquals("duoledger_monitor", channel.id)
        assertEquals(NotificationManager.IMPORTANCE_NONE, channel.importance)
    }

    @Test fun noListenerStatePersistsAfterDestruction() {
        val controller = Robolectric.buildService(LedgerNotificationListenerService::class.java).create()
        controller.get().onListenerConnected()
        assertTrue(MonitorStateBridge.snapshots.value.listenerConnected)
        controller.destroy()
        assertFalse(MonitorStateBridge.snapshots.value.listenerConnected)
    }

    @Test fun mediaDwellAndHeartbeatTriggerRealRequestsAndStopWhenDisabled() {
        login()
        val main = shadowOf(Looper.getMainLooper())
        fun awaitState(predicate: () -> Boolean) {
            repeat(300) {
                main.idle()
                if (predicate()) return
                Thread.sleep(10)
            }
            fail("Media state timeout: ${MonitorStateBridge.localMusic.value.lastDecision}")
        }
        MockWebServer().use { server ->
            server.start()
            app.sessionStore.baseUrl = server.url("/").toString()
            repeat(3) {
                server.enqueue(MockResponse().setBody("""{"accepted":true,"filter_decision":"trusted","recorded_history":false}"""))
            }
            shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationListenerAccessGranted(component, true)
            val controller = Robolectric.buildService(LedgerNotificationListenerService::class.java).create()
            val listener = controller.get()
            try {
                val notification = Notification().apply {
                    flags = Notification.FLAG_ONGOING_EVENT
                    extras.putString(Notification.EXTRA_TITLE, "钢琴演奏")
                    extras.putString(Notification.EXTRA_TEMPLATE, Notification.MediaStyle::class.java.name)
                }
                shadowOf(listener).addActiveNotification("tv.danmaku.bili", 1, notification)
                listener.onListenerConnected()
                MusicSessionMonitor.refresh(app, force = true)
                awaitState { MonitorStateBridge.localMusic.value.lastDecision.contains("观察中") }
                main.idleFor(Duration.ofSeconds(14))
                assertEquals(0, server.requestCount)
                main.idleFor(Duration.ofSeconds(2))
                awaitState { MonitorStateBridge.localMusic.value.status == "playing" }
                assertEquals(1, server.requestCount)
                main.idleFor(Duration.ofMinutes(3))
                awaitState { server.requestCount == 2 }
                app.sessionStore.musicCaptureEnabled = false
                MusicSessionMonitor.refresh(app)
                awaitState { server.requestCount == 3 }
                main.idleFor(Duration.ofMinutes(5))
                assertEquals(3, server.requestCount)
                assertEquals("idle", MonitorStateBridge.localMusic.value.status)
            } finally {
                controller.destroy()
            }
        }
    }

    // No activity, foreground service, or manual refresh is started in these tests.
    private fun backgroundBiliTest(block: (LedgerNotificationListenerService, MockWebServer) -> Unit) {
        login()
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationListenerAccessGranted(component, true)
        MockWebServer().use { server ->
            server.start()
            app.sessionStore.baseUrl = server.url("/").toString()
            val service = Robolectric.buildService(LedgerNotificationListenerService::class.java).create()
            try {
                service.get().onListenerConnected()
                block(service.get(), server)
            } finally {
                service.destroy()
            }
        }
    }

    private fun postMedia(listener: LedgerNotificationListenerService, name: String = "钢琴演奏") {
        val notification = Notification().apply {
            flags = Notification.FLAG_ONGOING_EVENT
            extras.putString(Notification.EXTRA_TITLE, name)
            extras.putString(Notification.EXTRA_TEMPLATE, Notification.MediaStyle::class.java.name)
        }
        shadowOf(listener).addActiveNotification("tv.danmaku.bili", 1, notification)
    }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun awaitMusic(expected: String) {
        repeat(300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (MonitorStateBridge.localMusic.value.lastDecision.contains(expected)) return
            Thread.sleep(10)
        }
        fail("Expected $expected, got ${MonitorStateBridge.localMusic.value.lastDecision}")
    }

    private fun accepted() = MockResponse().setBody("""{"accepted":true,"filter_decision":"trusted","recorded_history":true}""")

    @Test fun frequentBiliCallbacksCannotPostponeDwellForever() = backgroundBiliTest { listener, server ->
        server.enqueue(accepted())
        postMedia(listener)
        val sbn = listener.activeNotifications.single()
        repeat(8) {
            listener.onNotificationPosted(sbn)
            advance(400)
        }
        awaitMusic("观察中")
        assertEquals(0, server.requestCount)
        advance(16000)
        awaitMusic("已同步")
        assertEquals(1, server.requestCount)
        assertNotNull(MonitorStateBridge.localMusic.value.lastBackgroundPlay)
    }

    @Test fun missedMediaCallbackRecoveredByAudioPlaybackChange() = backgroundBiliTest { listener, server ->
        server.enqueue(accepted())
        advance(1100)
        awaitMusic("未检测到音乐播放")
        shadowOf(app.getSystemService(AudioManager::class.java)).setActivePlaybackConfigurationsFor(
            listOf(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()), true)
        // The media card becomes visible late and its posted callback is missing.
        advance(1500)
        postMedia(listener)
        advance(5000)
        awaitMusic("观察中")
        advance(16000)
        awaitMusic("已同步")
        assertEquals(1, server.requestCount)
    }

    @Test fun firstUploadFailureRetriesWithoutOpeningAppOrRepeatingDwell() = backgroundBiliTest { listener, server ->
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(accepted())
        postMedia(listener)
        advance(1100)
        awaitMusic("观察中")
        advance(16000)
        awaitMusic("上报失败")
        assertEquals(1, server.requestCount)
        advance(6000)
        awaitMusic("已同步")
        assertEquals(2, server.requestCount)
    }

    @Test fun foregroundSuccessDoesNotMaskBackgroundFailure() = backgroundBiliTest { listener, server ->
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(accepted())
        postMedia(listener)
        advance(1100)
        awaitMusic("观察中")
        advance(16000)
        awaitMusic("上报失败")
        val check = MonitorStateBridge.localMusic.value.lastBackgroundCheck
        assertTrue(check.orEmpty().contains("上报失败"))
        MonitorStateBridge.activityVisible = true
        MusicSessionMonitor.refresh(app, force = true)
        awaitMusic("已同步")
        assertEquals(check, MonitorStateBridge.localMusic.value.lastBackgroundCheck)
        assertNull(MonitorStateBridge.localMusic.value.lastBackgroundPlay)
        advance(6000)
        assertEquals(2, server.requestCount)
    }

    @Test fun noStaleSongReplayIfPlaybackEndsDuringBackoff() = backgroundBiliTest { listener, server ->
        server.enqueue(MockResponse().setResponseCode(503))
        postMedia(listener)
        advance(1100)
        awaitMusic("观察中")
        advance(16000)
        awaitMusic("上报失败")
        listener.cancelAllNotifications()
        advance(6000)
        awaitMusic("未检测到音乐播放")
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectedBiliVideoDoesNotRetryOnEveryProgressNotification() = backgroundBiliTest { listener, server ->
        server.enqueue(MockResponse().setBody("""{"accepted":false,"filter_decision":"cache_non_music","recorded_history":false}"""))
        postMedia(listener, "今天出去走走")
        advance(1100)
        awaitMusic("观察中")
        advance(16000)
        awaitMusic("非音乐")
        val sbn = listener.activeNotifications.single()
        repeat(6) {
            listener.onNotificationPosted(sbn)
            advance(5000)
        }
        assertEquals(1, server.requestCount)
        assertNull(MonitorStateBridge.localMusic.value.lastBackgroundPlay)
    }

    @Test fun twoRegistrationsKeepOnePeriodicWorkerAndLogoutRejectsPendingCallbacks() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        workInitialized = true
        login()
        val previous = requireNotNull(app.sessionStore.currentSession)
        repeat(2) {
            val scheduled = app.syncManager.schedulePeriodicSync().result
            shadowOf(Looper.getMainLooper()).idle()
            scheduled.get(5, TimeUnit.SECONDS)
        }
        val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork("duoledger_sync_periodic").get(5, TimeUnit.SECONDS)
        assertEquals(1, work.count { !it.state.isFinished })
        val event = LocalEventRecord("offline", "sms", null, "95555", "支付8元", "2026-12-01T00:00:00Z", "PENDING")
        runBlocking { app.capture(previous) { listOf(event) } }
        val immediate = WorkManager.getInstance(app).getWorkInfosForUniqueWork("duoledger_sync_now").get(5, TimeUnit.SECONDS)
        assertTrue(immediate.isNotEmpty())
        app.logout()
        var invoked = false
        runBlocking { app.capture(previous) { invoked = true; emptyList() } }
        assertFalse(invoked)
        assertEquals(1, app.pendingEventStore.countPending(previous.owner))
        val afterLogout = WorkManager.getInstance(app).getWorkInfosForUniqueWork("duoledger_sync_now").get(5, TimeUnit.SECONDS)
        assertTrue(afterLogout.all { it.state.isFinished })
        shadowOf(Looper.getMainLooper()).idle()
    }
}
