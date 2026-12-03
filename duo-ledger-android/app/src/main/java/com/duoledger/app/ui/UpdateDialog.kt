package com.duoledger.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.update.ReleaseManifest
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun UpdateDialog(
    manifest: ReleaseManifest,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val updateManager = DuoLedgerApp.instance.updateManager
    val scope = rememberCoroutineScope()

    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var needsInstallPermission by remember { mutableStateOf(false) }

    val sizeMbText = remember(manifest.sizeBytes) {
        if (manifest.sizeBytes > 0L) String.format("%.1f MB", manifest.sizeBytes / 1024.0 / 1024.0)
        else "轻量包"
    }

    fun triggerInstall(apk: File) {
        if (!updateManager.canInstallPackages()) {
            needsInstallPermission = true
            updateManager.openInstallPermissionSettings(context)
            return
        }
        needsInstallPermission = false
        runCatching {
            updateManager.launchInstaller(context, apk)
        }.onFailure {
            errorMsg = "无法拉起系统安装器：${it.message}"
        }
    }

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        title = {
            Text(
                text = "发现新版本 v${manifest.versionName}",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "版本编号：build ${manifest.versionCode} · 大小约 $sizeMbText",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B)
                )
                if (manifest.changelog.isNotBlank()) {
                    Text(
                        text = manifest.changelog,
                        fontSize = 13.5.sp,
                        color = Color(0xFF1E293B)
                    )
                }
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "正在下载更新包 ${(progress * 100).toInt()}%…",
                        fontSize = 12.sp,
                        color = PrimaryBlue
                    )
                }
                if (needsInstallPermission) {
                    Text(
                        text = "请在系统设置中开启「允许来自此来源的应用」，返回后点击下方「立即安装」。",
                        fontSize = 12.sp,
                        color = PrimaryBlue
                    )
                }
                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        fontSize = 12.sp,
                        color = ExpenseRed
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !downloading,
                onClick = {
                    val existing = downloadedApk
                    if (existing != null && existing.exists()) {
                        triggerInstall(existing)
                        return@Button
                    }
                    downloading = true
                    errorMsg = null
                    progress = 0f
                    scope.launch {
                        val result = updateManager.downloadApk(manifest) { p ->
                            progress = p
                        }
                        downloading = false
                        result.onSuccess { file ->
                            downloadedApk = file
                            triggerInstall(file)
                        }.onFailure { err ->
                            errorMsg = err.message ?: "下载失败"
                        }
                    }
                }
            ) {
                Text(
                    when {
                        downloading -> "下载中…"
                        downloadedApk != null -> "立即安装"
                        else -> "立即更新"
                    }
                )
            }
        },
        dismissButton = {
            if (!downloading) {
                TextButton(onClick = onDismiss) {
                    Text("稍后再说")
                }
            }
        }
    )
}
