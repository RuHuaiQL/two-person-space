package com.duoledger.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    val myName = friendlyMemberName(user?.displayName, user?.username)

    var healthText by remember { mutableStateOf("正在检测 VPS 连接…") }
    var healthOk by remember { mutableStateOf<Boolean?>(null) }

    var rulesCfg by remember { mutableStateOf(CaptureFilters.currentRules()) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var syncingRules by remember { mutableStateOf(false) }
    var availableRelease by remember { mutableStateOf<ReleaseManifest?>(null) }

    LaunchedEffect(Unit) {
        runCatching {
            val h = app.api.health()
            healthOk = true
            healthText = "VPS 在线 · 后端 v${h.version}"
        }.onFailure {
            healthOk = false
            healthText = "连接异常：${it.message}"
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
            .padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. 极简三段式顶栏
        ModuleTopBar(
            title = "我的空间",
            leadingIcon = Icons.Rounded.Person,
            leadingTint = PrimaryBlue,
            trailingBadgeText = "v${BuildConfig.VERSION_NAME}"
        )

        // 2. 紫粉渐变个人名片主卡（呼应第二张参考图左屏主卡）
        val cardShape = RoundedCornerShape(26.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 18.dp,
                    shape = cardShape,
                    ambientColor = PrimaryBlue.copy(alpha = 0.28f),
                    spotColor = PrimaryBlue.copy(alpha = 0.36f)
                )
                .clip(cardShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF282058), Color(0xFF6B4AE8), Color(0xFFE38388)),
                        start = Offset(0f, 0f),
                        end = Offset(1050f, 680f)
                    )
                )
                .border(1.dp, Color.White.copy(alpha = 0.20f), cardShape)
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(LimeAccent)
                            .border(2.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = myName.take(3),
                            color = InkDark,
                            fontSize = if (myName.length <= 2) 18.sp else 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = myName,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "@${user?.username ?: "-"} · DuoLedger 双人空间",
                            color = Color.White.copy(alpha = 0.80f),
                            fontSize = 12.sp
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when (healthOk) {
                                        true -> LimeAccent
                                        false -> Color(0xFFFFB4A2)
                                        null -> Color.White.copy(alpha = 0.6f)
                                    }
                                )
                        )
                        Text(
                            text = healthText,
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Text(
                    text = "服务器：${app.sessionStore.baseUrl}",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 3. 双色粉彩快捷操作卡（呼应第二张参考图右屏 Add Income / Add Expense 双卡）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PastelStatTile(
                label = if (checkingUpdate) "检查更新中…" else "检查 App 更新",
                value = "v${BuildConfig.VERSION_NAME}",
                sublabel = "build ${BuildConfig.VERSION_CODE}",
                icon = Icons.Rounded.SystemUpdate,
                containerColor = LilacSoft,
                iconBgColor = PrimaryBlue,
                onClick = {
                    if (checkingUpdate) return@PastelStatTile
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
            )
            PastelStatTile(
                label = if (syncingRules) "同步规则中…" else "同步捕获规则",
                value = "v${rulesCfg.version}",
                sublabel = "免重装实时生效",
                icon = Icons.Rounded.Sync,
                containerColor = MintSoft,
                iconBgColor = IncomeGreen,
                onClick = {
                    if (syncingRules) return@PastelStatTile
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
            )
        }

        if (!updateStatus.isNullOrBlank()) {
            val isErr = updateStatus!!.contains("失败") || updateStatus!!.contains("异常")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isErr) PeachSoft else LilacSoft,
                border = BorderStroke(1.dp, (if (isErr) ExpenseRed else PrimaryBlue).copy(alpha = 0.24f))
            ) {
                Text(
                    text = updateStatus!!,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isErr) ExpenseRed else PrimaryBlue
                )
            }
        }

        // 4. 空间信息与二期拓展（柔白圆角卡片）
        SoftSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(LilacSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.CloudDone, contentDescription = null, tint = PrimaryBlue, modifier = Modifier.size(19.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text("远程捕获规则详情", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                        Text("规则 v${rulesCfg.version} · 更新于 ${rulesCfg.updatedAt}", fontSize = 12.sp, color = TextSecondary)
                    }
                }
                HorizontalDivider(color = Color(0xFFEFEDF6))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(0xFFF3F9E6)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = LimeDeep, modifier = Modifier.size(19.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text("双人空间拓展预留", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                        Text("后续可直接挂载双人待办、纪念日倒数、预算管理等功能，共享当前登录态与 VPS 底座。", fontSize = 12.sp, color = TextSecondary)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 5. 柔和珊瑚红退出登录按钮
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .bouncyClickable(pressedScale = 0.97f) {
                    KeepAliveForegroundService.stop(context)
                    app.sessionStore.clearSession()
                    onLogout()
                }
                .clip(RoundedCornerShape(18.dp))
                .background(PeachSoft)
                .border(1.dp, ExpenseRed.copy(alpha = 0.25f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.Logout, contentDescription = null, tint = ExpenseRed, modifier = Modifier.size(18.dp))
                Text("退出登录", color = ExpenseRed, fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
