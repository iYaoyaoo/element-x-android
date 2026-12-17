/*
 * Copyright (c) 2026 IM-CtPro fork.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.preferences.impl.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 服务器 `latest.json` 的解析结果（字段见 deploy/updater/updater.py）。 */
data class UpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val build: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
    val publishedAt: String,
)

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val manual: Boolean) : UpdateUiState
    data class Available(val info: UpdateInfo) : UpdateUiState
    data class Downloading(val info: UpdateInfo, val progress: Int, val downloaded: Long, val total: Long) : UpdateUiState
    data class ReadyToInstall(val info: UpdateInfo) : UpdateUiState
    data class Error(val message: String, val manual: Boolean) : UpdateUiState
}

/**
 * IM-CtPro 应用内更新（build-33 起）。
 *
 * 流程：GET https://<推送同域名>:8443/update/latest.json → 比较 versionCode → 用户确认后
 * GET /update/app-release.apk（HTTPS，支持 Range 断点续传，OkHttp）→ SHA-256 校验 → FileProvider 调起系统安装。
 * 更新服务器地址与内置推送共用（从 internal_push_distributor 的 endpoint 推导），不在源码中写死域名。
 */
object AppUpdateManager {
    private const val PREFS_NAME = "im_ctpro_update"
    private const val PREF_LAST_AUTO_CHECK = "last_auto_check"
    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val MAX_APK_BYTES = 300L * 1024L * 1024L
    private const val APK_FILE_NAME = "im-ctpro-update.apk"
    private const val PUSH_PREFS = "internal_push_distributor"
    private const val PUSH_PREF_ENDPOINT = "endpoint"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    private var appContext: Context? = null
    @Volatile private var downloadCall: Call? = null
    @Volatile private var cancelRequested: Boolean = false
    private var baseUrl: String? = null

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun pref(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 与内置推送共用同一域名+端口（8443），从推送保存的 endpoint（https://<domain>:8443/ntfy/up...）推导。 */
    private fun resolveBaseUrl(context: Context): String? {
        val prefs = context.getSharedPreferences(PUSH_PREFS, Context.MODE_PRIVATE)
        val endpoint = prefs.getString(PUSH_PREF_ENDPOINT, null) ?: return null
        val base = endpoint.substringBefore("/ntfy/").trimEnd('/')
        return if (base.startsWith("https://")) base else null
    }

    private fun parseUpdateInfo(body: String): UpdateInfo {
        val jo = JSONObject(body)
        val versionCode = jo.optLong("versionCode", 0L)
        val versionName = jo.optString("versionName", "")
        if (versionName.isEmpty() && versionCode <= 0L) throw IllegalStateException("更新信息格式错误")
        return UpdateInfo(
            versionName = versionName,
            versionCode = versionCode,
            build = jo.optString("build", ""),
            apkUrl = jo.optString("apkUrl", "app-release.apk").ifEmpty { "app-release.apk" },
            sha256 = jo.optString("sha256", ""),
            sizeBytes = jo.optLong("sizeBytes", 0L),
            notes = jo.optString("notes", ""),
            publishedAt = jo.optString("publishedAt", ""),
        )
    }

    private fun isNewer(info: UpdateInfo, currentVersionCode: Long, currentVersionName: String): Boolean {
        if (info.versionCode > 0L && currentVersionCode > 0L) return info.versionCode > currentVersionCode
        return compareVersions(info.versionName, currentVersionName) > 0
    }

    private fun compareVersions(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    private fun resolveApkUrl(base: String, info: UpdateInfo): String {
        val raw = info.apkUrl
        return if (raw.startsWith("https://")) raw else "$base/update/${raw.trimStart('/')}"
    }

    private fun apkDir(context: Context): File {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /**
     * 检查更新。[manual] = true 时不受 6 小时节流限制，结果（已是最新/失败）会显示对话框；
     * 自动检查（manual=false）静默失败，只在发现新版本时由 [AppUpdateHost] 弹窗。
     */
    fun checkForUpdate(context: Context, currentVersionCode: Long, currentVersionName: String, manual: Boolean) {
        val app = context.applicationContext
        appContext = app
        val current = _state.value
        if (current is UpdateUiState.Checking || current is UpdateUiState.Downloading) return
        if (!manual) {
            val last = pref(app).getLong(PREF_LAST_AUTO_CHECK, 0L)
            if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS) return
        }
        val base = resolveBaseUrl(app)
        if (base == null) {
            if (manual) _state.value = UpdateUiState.Error("未找到更新服务器（需先登录并启用内置推送）", true)
            return
        }
        baseUrl = base
        _state.value = UpdateUiState.Checking
        scope.launch {
            try {
                val request = Request.Builder()
                    .url("$base/update/latest.json")
                    .header("Cache-Control", "no-cache")
                    .build()
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("服务器返回 HTTP ${resp.code}")
                    val info = parseUpdateInfo(resp.body?.string().orEmpty())
                    pref(app).edit().putLong(PREF_LAST_AUTO_CHECK, System.currentTimeMillis()).apply()
                    _state.value = if (isNewer(info, currentVersionCode, currentVersionName)) {
                        UpdateUiState.Available(info)
                    } else {
                        UpdateUiState.UpToDate(manual)
                    }
                }
            } catch (e: Exception) {
                _state.value = UpdateUiState.Error(e.message ?: e.javaClass.simpleName, manual)
            }
        }
    }

    /** 从当前 Available（或已有完整已下载文件）开始下载 APK（支持 .part 断点续传 + SHA-256 校验）。 */
    fun startDownload(context: Context? = null) {
        val app = context?.applicationContext ?: appContext ?: return
        val cur = _state.value
        if (cur !is UpdateUiState.Available) return
        val info = cur.info
        val base = baseUrl ?: resolveBaseUrl(app) ?: return
        baseUrl = base
        cancelRequested = false
        _state.value = UpdateUiState.Downloading(info, 0, 0L, info.sizeBytes)
        scope.launch {
            try {
                val target = File(apkDir(app), APK_FILE_NAME)
                val part = File(target.parentFile, APK_FILE_NAME + ".part")
                // 之前已完整下载且校验通过：直接进入安装，不重复下载
                if (target.exists() && target.length() > 0L) {
                    if (info.sha256.isNotEmpty() && sha256(target).equals(info.sha256, ignoreCase = true)) {
                        _state.value = UpdateUiState.ReadyToInstall(info)
                        return@launch
                    }
                    target.delete()
                }
                if (part.exists() && info.sizeBytes > 0L && part.length() > info.sizeBytes) part.delete()
                val startAt = if (part.exists()) part.length() else 0L
                val builder = Request.Builder().url(resolveApkUrl(base, info))
                if (startAt > 0L) builder.header("Range", "bytes=$startAt-")
                val call = client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build().newCall(builder.build())
                downloadCall = call
                var downloaded = 0L
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("下载返回 HTTP ${resp.code}")
                        val append = resp.code == 206 && startAt > 0L
                        downloaded = if (append) startAt else 0L
                        FileOutputStream(part, append).use { out ->
                            resp.body?.byteStream()?.use { input ->
                                val buf = ByteArray(64 * 1024)
                                var lastUpdate = 0L
                                while (true) {
                                    if (call.isCanceled()) throw IOException("cancelled")
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    downloaded += n
                                    if (downloaded > MAX_APK_BYTES) throw IllegalStateException("安装包过大")
                                    val now = System.currentTimeMillis()
                                    if (now - lastUpdate >= 250L) {
                                        lastUpdate = now
                                        val total = if (info.sizeBytes > 0L) info.sizeBytes else downloaded
                                        val progress = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                                        _state.value = UpdateUiState.Downloading(info, progress, downloaded, total)
                                    }
                                }
                                out.flush()
                            }
                        }
                    }
                } finally {
                    downloadCall = null
                }
                if (cancelRequested) {
                    cancelRequested = false
                    _state.value = UpdateUiState.Idle
                    return@launch
                }
                if (info.sizeBytes > 0L && part.length() != info.sizeBytes) {
                    throw IllegalStateException("下载不完整（${part.length()}/${info.sizeBytes} 字节），请重试")
                }
                if (info.sha256.isNotEmpty() && !sha256(part).equals(info.sha256, ignoreCase = true)) {
                    part.delete()
                    throw IllegalStateException("安装包校验失败（SHA-256 不匹配），请重试")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IllegalStateException("无法保存安装包")
                _state.value = UpdateUiState.ReadyToInstall(info)
            } catch (e: Exception) {
                downloadCall = null
                if (cancelRequested) {
                    cancelRequested = false
                    _state.value = UpdateUiState.Idle
                } else {
                    _state.value = UpdateUiState.Error("下载失败：${e.message ?: e.javaClass.simpleName}", true)
                }
            }
        }
    }

    fun cancelDownload() {
        cancelRequested = true
        downloadCall?.cancel()
    }

    /** 关闭当前提示（不影响进行中的下载，也不删除已下载的 APK）。 */
    fun dismiss() {
        if (_state.value !is UpdateUiState.Downloading) {
            _state.value = UpdateUiState.Idle
        }
    }

    /** 调起系统安装（必要时先跳到「安装未知应用」授权页）。 */
    fun install(context: Context) {
        val ctx = context
        if (_state.value !is UpdateUiState.ReadyToInstall) return
        val apk = File(apkDir(ctx.applicationContext), APK_FILE_NAME)
        if (!apk.exists() || apk.length() == 0L) {
            _state.value = UpdateUiState.Error("安装包不存在，请重新下载", true)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (_: Exception) {
            }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (e: Exception) {
            _state.value = UpdateUiState.Error("无法启动安装：${e.message ?: e.javaClass.simpleName}", true)
        }
    }
}
