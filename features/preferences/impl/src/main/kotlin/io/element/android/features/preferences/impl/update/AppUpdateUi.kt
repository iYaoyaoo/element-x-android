/*
 * Copyright (c) 2026 IM-CtPro fork.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.preferences.impl.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.element.android.libraries.core.meta.BuildMeta
import io.element.android.libraries.designsystem.components.dialogs.AlertDialog
import io.element.android.libraries.designsystem.components.dialogs.ConfirmationDialog
import java.util.Locale

internal fun formatSizeMb(bytes: Long): String =
    if (bytes <= 0L) "" else String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

private fun updateDialogText(info: UpdateInfo, buildMeta: BuildMeta): String = buildString {
    append("当前版本 v${buildMeta.versionName}（${buildMeta.versionCode}）\n")
    append("新版本 v${info.versionName}（${info.versionCode}）")
    if (info.build.isNotEmpty()) append(" · ${info.build}")
    if (info.sizeBytes > 0L) append(" · ${formatSizeMb(info.sizeBytes)}")
    if (info.notes.isNotBlank() && !info.notes.startsWith("build-")) {
        append("\n\n").append(info.notes)
    }
    append("\n\n安装包从自建服务器下载（HTTPS，支持断点续传与 SHA-256 校验）。")
}

/**
 * 应用内更新提示宿主（MainActivity 根布局里挂一次）：
 *  - 启动时自动检查（6 小时节流），发现新版本弹「发现新版本」对话框；
 *  - 下载中显示进度（可转后台下载/取消）、下载完成提示安装；
 *  - 手动检查（关于页「检查更新」）的「已是最新 / 失败」结果也在这里用对话框呈现。
 */
@Composable
fun AppUpdateHost(buildMeta: BuildMeta) {
    val context = LocalContext.current
    val state by AppUpdateManager.state.collectAsState()
    var dismissedAvailable by remember { mutableStateOf<Long?>(null) }
    var downloadHidden by remember { mutableStateOf(false) }
    val isDownloading = state is UpdateUiState.Downloading

    LaunchedEffect(Unit) {
        AppUpdateManager.checkForUpdate(
            context = context,
            currentVersionCode = buildMeta.versionCode,
            currentVersionName = buildMeta.versionName,
            manual = false,
        )
    }
    LaunchedEffect(isDownloading) {
        if (!isDownloading) downloadHidden = false
    }

    when (val s = state) {
        is UpdateUiState.Available -> {
            if (dismissedAvailable != s.info.versionCode) {
                ConfirmationDialog(
                    title = "发现新版本 v${s.info.versionName}",
                    content = updateDialogText(s.info, buildMeta),
                    submitText = "立即更新",
                    cancelText = "稍后",
                    onSubmitClick = { AppUpdateManager.startDownload(context) },
                    onDismiss = { dismissedAvailable = s.info.versionCode },
                )
            }
        }
        is UpdateUiState.Downloading -> {
            if (!downloadHidden) {
                ConfirmationDialog(
                    title = "正在下载更新 v${s.info.versionName}",
                    content = "已下载 ${s.progress}%（${formatSizeMb(s.downloaded)} / ${formatSizeMb(s.total)}）\n下载完成后会提示安装，请保持网络连接。",
                    submitText = "后台下载",
                    cancelText = "取消下载",
                    onSubmitClick = { downloadHidden = true },
                    onCancelClick = { AppUpdateManager.cancelDownload() },
                    onDismiss = { downloadHidden = true },
                )
            }
        }
        is UpdateUiState.ReadyToInstall -> {
            ConfirmationDialog(
                title = "下载完成",
                content = "IM-CtPro v${s.info.versionName} 已下载完成。\n点击「安装」后按系统提示允许安装未知应用（首次需要授权一次）。",
                submitText = "安装",
                cancelText = "稍后",
                onSubmitClick = { AppUpdateManager.install(context) },
                onDismiss = { AppUpdateManager.dismiss() },
            )
        }
        is UpdateUiState.UpToDate -> {
            if (s.manual) {
                AlertDialog(
                    title = "检查更新",
                    content = "当前已是最新版本 v${buildMeta.versionName}（${buildMeta.versionCode}）",
                    submitText = "好的",
                    onDismiss = { AppUpdateManager.dismiss() },
                )
            }
        }
        is UpdateUiState.Error -> {
            if (s.manual) {
                ConfirmationDialog(
                    title = "检查更新失败",
                    content = s.message,
                    submitText = "重试",
                    cancelText = "关闭",
                    onSubmitClick = {
                        AppUpdateManager.dismiss()
                        AppUpdateManager.checkForUpdate(
                            context = context,
                            currentVersionCode = buildMeta.versionCode,
                            currentVersionName = buildMeta.versionName,
                            manual = true,
                        )
                    },
                    onDismiss = { AppUpdateManager.dismiss() },
                )
            }
        }
        UpdateUiState.Checking, UpdateUiState.Idle -> Unit
    }
}

/** 关于页「检查更新」副标题文案（根据当前更新状态给出可点击动作的提示）。 */
fun updateStatusText(state: UpdateUiState, versionName: String, versionCode: Long): String = when (state) {
    UpdateUiState.Idle -> "当前版本 v$versionName（$versionCode）"
    UpdateUiState.Checking -> "正在检查更新…"
    is UpdateUiState.UpToDate -> "已是最新版本 v$versionName，点击再次检查"
    is UpdateUiState.Available -> "发现新版本 v${state.info.versionName}，点击下载"
    is UpdateUiState.Downloading -> "正在下载 v${state.info.versionName}… ${state.progress}%"
    is UpdateUiState.ReadyToInstall -> "v${state.info.versionName} 已下载，点击安装"
    is UpdateUiState.Error -> "检查失败，点击重试"
}
