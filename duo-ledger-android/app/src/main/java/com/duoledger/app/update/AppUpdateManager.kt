package com.duoledger.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.duoledger.app.BuildConfig
import com.duoledger.app.data.SessionStore
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ReleaseManifest(
    @SerializedName("version_code") val versionCode: Int,
    @SerializedName("version_name") val versionName: String,
    @SerializedName("apk_url") val apkUrl: String,
    val sha256: String,
    @SerializedName("size_bytes") val sizeBytes: Long = 0L,
    val changelog: String = "",
    @SerializedName("published_at") val publishedAt: String? = null
)

class AppUpdateManager(
    private val context: Context,
    private val sessionStore: SessionStore
) {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdate(): Result<ReleaseManifest?> = withContext(Dispatchers.IO) {
        runCatching {
            val base = sessionStore.baseUrl.trimEnd('/')
            val url = "$base/releases/latest.json?t=${System.currentTimeMillis()}"
            val req = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 404) return@use null
                if (!resp.isSuccessful) error("检查更新失败 (HTTP ${resp.code})")
                val text = resp.body?.string().orEmpty()
                val manifest = gson.fromJson(text, ReleaseManifest::class.java)
                    ?: error("更新清单解析失败")
                if (manifest.versionCode > BuildConfig.VERSION_CODE) manifest else null
            }
        }
    }

    suspend fun downloadApk(
        manifest: ReleaseManifest,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // 清理旧缓存 APK，避免额外磁盘占用
            updatesDir.listFiles()?.forEach { it.delete() }

            val targetFile = File(updatesDir, "duoledger-v${manifest.versionCode}.apk")
            val baseResolved = resolveApkUrl(manifest.apkUrl)
            val sep = if (baseResolved.contains("?")) "&" else "?"
            val resolvedUrl = "$baseResolved${sep}v=${manifest.versionCode}&t=${System.currentTimeMillis()}"
            val req = Request.Builder()
                .url(resolvedUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("下载安装包失败 (HTTP ${resp.code})")
                val body = resp.body ?: error("安装包响应体为空")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: manifest.sizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                        output.flush()
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (manifest.sha256.isNotBlank() && !actualSha.equals(manifest.sha256.trim(), ignoreCase = true)) {
                    targetFile.delete()
                    error("安装包校验失败（SHA-256 不匹配），请重试")
                }
                onProgress(1f)
                targetFile
            }
        }
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(activityContext: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
        }
    }

    fun launchInstaller(activityContext: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activityContext.startActivity(intent)
    }

    private fun resolveApkUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }
        val base = sessionStore.baseUrl.trimEnd('/')
        val path = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "$base$path"
    }
}
