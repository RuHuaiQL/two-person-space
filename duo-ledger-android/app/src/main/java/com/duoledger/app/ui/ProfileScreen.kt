package com.duoledger.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duoledger.app.BuildConfig
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.capture.CaptureFilters
import com.duoledger.app.capture.KeepAliveForegroundService
import com.duoledger.app.update.ReleaseManifest
import kotlinx.coroutines.launch

@Composable
fun ProfileScreen(onLogout: () -> Unit) {
    val context = LocalContext.current
    val app = DuoLedgerApp.instance
    val scope = rememberCoroutineScope()
    val user = app.sessionStore.currentUser
    var healthText by remember { mutableStateOf("正在检测 VPS 连接…") }

    var rulesCfg by remember { mutableStateOf(CaptureFilters.currentRules()) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var syncingRules by remember { mutableStateOf(false) }
    var availableRelease by remember { mutableStateOf<ReleaseManifest?>(null) }

    LaunchedEffect(Unit) {
        healthText = runCatching {
            val h = app.api.health()
            "已连接 VPS（状态：${h.status}，版本：v${h.version}）"
        }.getOrElse {
            "连接异常：${it.message}"
        }
    }

    availableRelease?.let { manifest ->
        UpdateDialog(
            manifest = manifest,
            onDismiss = { availableRelease = null }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("我的与双人空间", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        MagicBentoCard(
            orderIndex = 0,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("当前账号：${user?.displayName ?: "-"} (@${user?.username ?: "-"})", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text("服务器：${app.sessionStore.baseUrl}", fontSize = 13.sp, color = Color(0xFF475569))
                Text(healthText, fontSize = 13.sp, color = PrimaryBlue)
            }
        }

        // 应用版本、OTA 一键更新与远程捕获规则同步
        MagicBentoCard(
            orderIndex = 1,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("版本更新与动态规则", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    text = "App 版本：v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    fontSize = 13.sp,
                    color = Color(0xFF334155)
                )
                Text(
                    text = "捕获规则：v${rulesCfg.version}（更新于 ${rulesCfg.updatedAt}）",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B)
                )
                if (!updateStatus.isNullOrBlank()) {
                    Text(
                        text = updateStatus!!,
                        fontSize = 12.sp,
                        color = if (updateStatus!!.contains("失败") || updateStatus!!.contains("异常")) ExpenseRed else PrimaryBlue
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !checkingUpdate,
                        onClick = {
                            checkingUpdate = true
                            updateStatus = "正在向 VPS 检查新版本…"
                            scope.launch {
                                app.updateManager.checkForUpdate()
                                    .onSuccess { manifest ->
                                        if (manifest != null) {
                                            updateStatus = "发现新版本 v${manifest.versionName} (build ${manifest.versionCode})"
                                            availableRelease = manifest
                                        } else {
                                            updateStatus = "当前已是最新版本 v${BuildConfig.VERSION_NAME}"
                                        }
                                    }
                                    .onFailure { err ->
                                        updateStatus = "检查更新失败：${err.message}"
                                    }
                                checkingUpdate = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (checkingUpdate) "检查中…" else "检查 App 更新", fontSize = 13.sp)
                    }
                    OutlinedButton(
                        enabled = !syncingRules,
                        onClick = {
                            syncingRules = true
                            updateStatus = "正在拉取最新捕获规则…"
                            scope.launch {
                                app.captureRulesStore.syncFromServer()
                                    .onSuccess { cfg ->
                                        rulesCfg = cfg
                                        updateStatus = "规则已同步至 v${cfg.version}（免重装实时生效）"
                                    }
                                    .onFailure { err ->
                                        updateStatus = "同步规则失败：${err.message}"
                                    }
                                syncingRules = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (syncingRules) "同步中…" else "同步捕获规则", fontSize = 13.sp)
                    }
                }
            }
        }

        MagicBentoCard(
            orderIndex = 2,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("二期拓展模块预留区", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("后续可在此直接挂载双人待办、纪念日倒数、预算管理等功能，共享当前登录态与 VPS 底座。", fontSize = 12.sp, color = Color(0xFF64748B))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Button(
            onClick = {
                KeepAliveForegroundService.stop(context)
                app.sessionStore.clearSession()
                onLogout()
            },
            colors = ButtonDefaults.buttonColors(containerColor = ExpenseRed),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("退出登录")
        }
    }
}
