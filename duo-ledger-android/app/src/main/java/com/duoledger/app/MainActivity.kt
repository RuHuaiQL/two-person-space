package com.duoledger.app

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.duoledger.app.capture.KeepAliveForegroundService
import com.duoledger.app.capture.LedgerNotificationListenerService
import com.duoledger.app.ui.AutoCaptureScreen
import com.duoledger.app.ui.DuoLedgerTheme
import com.duoledger.app.ui.JellyBottomBar
import com.duoledger.app.ui.JellyRadioItem
import com.duoledger.app.ui.LedgerScreen
import com.duoledger.app.ui.LoginScreen
import com.duoledger.app.ui.MusicScreen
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

@Composable
private fun DuoLedgerRoot() {
    val app = DuoLedgerApp.instance
    val context = LocalContext.current
    var loggedIn by remember { mutableStateOf(app.sessionStore.isLoggedIn()) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var pendingUpdate by remember { mutableStateOf<ReleaseManifest?>(null) }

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
            if (app.sessionStore.keepAliveEnabled) {
                KeepAliveForegroundService.start(context)
            } else {
                LedgerNotificationListenerService.ensureRebound(context)
            }
            app.syncManager.triggerImmediateSync()
        }
    }

    pendingUpdate?.let { manifest ->
        UpdateDialog(
            manifest = manifest,
            onDismiss = { pendingUpdate = null }
        )
    }

    if (!loggedIn) {
        LoginScreen(onLoginSuccess = { loggedIn = true })
        return
    }

    val navItems = remember {
        listOf(
            JellyRadioItem(0, "账本", Icons.Default.AccountBalanceWallet),
            JellyRadioItem(1, "自动记账", Icons.Default.NotificationsActive),
            JellyRadioItem(2, "听歌", Icons.Default.MusicNote),
            JellyRadioItem(3, "我的", Icons.Default.Person)
        )
    }

    Scaffold(
        bottomBar = {
            JellyBottomBar(
                items = navItems,
                selectedTab = selectedTab,
                onSelect = { selectedTab = it }
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            Crossfade(
                targetState = selectedTab,
                animationSpec = tween(220),
                label = "mainTabCrossfade"
            ) { tab ->
                when (tab) {
                    0 -> LedgerScreen()
                    1 -> AutoCaptureScreen()
                    2 -> MusicScreen()
                    else -> ProfileScreen(onLogout = { loggedIn = false })
                }
            }
        }
    }
}
