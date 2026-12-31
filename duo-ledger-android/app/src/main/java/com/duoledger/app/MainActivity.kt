package com.duoledger.app

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.duoledger.app.capture.KeepAliveForegroundService
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.capture.MonitorStateBridge
import com.duoledger.app.ui.AppBackgroundBrush
import com.duoledger.app.ui.AutoCaptureScreen
import com.duoledger.app.ui.DuoLedgerTheme
import com.duoledger.app.ui.FloatingNavBar
import com.duoledger.app.ui.HomeScreen
import com.duoledger.app.ui.LedgerScreen
import com.duoledger.app.ui.LoginScreen
import com.duoledger.app.ui.MusicScreen
import com.duoledger.app.ui.NavTab
import com.duoledger.app.ui.ProfileScreen
import com.duoledger.app.ui.UpdateDialog
import com.duoledger.app.update.ReleaseManifest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyExcludeFromRecents(this, DuoLedgerApp.instance.sessionStore.hideFromRecents)
        setContent {
            DuoLedgerTheme {
                DuoLedgerRoot()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        MonitorStateBridge.activityVisible = true
    }

    override fun onStop() {
        MonitorStateBridge.activityVisible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        applyExcludeFromRecents(this, DuoLedgerApp.instance.sessionStore.hideFromRecents)
    }

    companion object {
        fun applyExcludeFromRecents(context: Context, exclude: Boolean) {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.appTasks?.forEach { task ->
                    task.setExcludeFromRecents(exclude)
                }
            }
        }
    }
}

private const val TAB_HOME = 0
private const val TAB_LEDGER = 1
private const val TAB_MUSIC = 2
private const val TAB_CAPTURE = 3
private const val TAB_PROFILE = 4

@Composable
private fun DuoLedgerRoot() {
    val app = DuoLedgerApp.instance
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var loggedIn by remember { mutableStateOf(app.sessionStore.isLoggedIn()) }
    var selectedTab by rememberSaveable { mutableIntStateOf(TAB_HOME) }
    var pendingUpdate by remember { mutableStateOf<ReleaseManifest?>(null) }
    val monitor by MonitorStateBridge.snapshots.collectAsState()
    var permission by remember { mutableStateOf(LedgerNotificationListenerService.isPermissionGranted(context)) }
    val captureAlert = !permission || !monitor.listenerConnected

    fun onVisible() {
        permission = LedgerNotificationListenerService.isPermissionGranted(context)
        if (!app.sessionStore.isLoggedIn()) return
        if (permission) {
            LedgerNotificationListenerService.requestRecovery(context)
            KeepAliveForegroundService.start(context)
        } else {
            KeepAliveForegroundService.stop(context)
        }
        com.duoledger.app.capture.MusicSessionMonitor.refresh(context)
    }

    LaunchedEffect(Unit) {
        launch { app.captureRulesStore.syncFromServer() }
        launch {
            app.updateManager.checkForUpdate().onSuccess { manifest ->
                if (manifest != null) pendingUpdate = manifest
            }
        }
    }

    LaunchedEffect(loggedIn) {
        if (loggedIn) {
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) onVisible()
            app.syncManager.schedulePeriodicSync()
            runCatching { app.syncManager.triggerImmediateSync() }
                .onFailure { MonitorStateBridge.appendDiagnostic("即时同步调度失败") }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onVisible()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    pendingUpdate?.let { manifest ->
        UpdateDialog(
            manifest = manifest,
            onDismiss = { pendingUpdate = null }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackgroundBrush)
    ) {
        if (!loggedIn) {
            LoginScreen(onLoginSuccess = {
                selectedTab = TAB_HOME
                loggedIn = true
            })
        } else {
            MainShell(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
                captureAlert = captureAlert,
                onLogout = { loggedIn = false }
            )
        }
    }
}

@Composable
private fun MainShell(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    captureAlert: Boolean,
    onLogout: () -> Unit
) {
    // 非首页时按返回键先回到首页
    BackHandler(enabled = selectedTab != TAB_HOME) { onSelectTab(TAB_HOME) }

    val tabs = remember {
        listOf(
            NavTab("首页", Icons.Rounded.Home),
            NavTab("账本", Icons.AutoMirrored.Rounded.ReceiptLong),
            NavTab("听歌", Icons.Rounded.MusicNote),
            NavTab("自动记账", Icons.Rounded.NotificationsActive),
            NavTab("我的", Icons.Rounded.Person)
        )
    }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            FloatingNavBar(
                tabs = tabs,
                selectedIndex = selectedTab,
                onSelect = onSelectTab,
                badgeIndices = if (captureAlert) setOf(TAB_CAPTURE) else emptySet()
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (
                        slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = 420f)) { it * dir / 5 } +
                            fadeIn(tween(240)) +
                            scaleIn(initialScale = 0.98f, animationSpec = tween(260))
                        ) togetherWith (
                        slideOutHorizontally(tween(200)) { -it * dir / 8 } +
                            fadeOut(tween(160))
                        )
                },
                label = "mainTabTransition"
            ) { tab ->
                when (tab) {
                    TAB_HOME -> HomeScreen(
                        onOpenLedger = { onSelectTab(TAB_LEDGER) },
                        onOpenMusic = { onSelectTab(TAB_MUSIC) },
                        onOpenCapture = { onSelectTab(TAB_CAPTURE) }
                    )
                    TAB_LEDGER -> LedgerScreen()
                    TAB_MUSIC -> MusicScreen()
                    TAB_CAPTURE -> AutoCaptureScreen()
                    else -> ProfileScreen(onLogout = onLogout)
                }
            }
        }
    }
}
