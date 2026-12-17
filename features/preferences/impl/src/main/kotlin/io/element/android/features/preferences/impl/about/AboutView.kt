/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.preferences.impl.about

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewParameter
import io.element.android.features.preferences.impl.update.AppUpdateManager
import io.element.android.features.preferences.impl.update.UpdateUiState
import io.element.android.features.preferences.impl.update.updateStatusText
import io.element.android.libraries.designsystem.components.preferences.PreferencePage
import io.element.android.libraries.designsystem.preview.ElementPreview
import io.element.android.libraries.designsystem.preview.PreviewsDayNight
import io.element.android.libraries.designsystem.theme.components.ListItem
import io.element.android.libraries.designsystem.theme.components.Text
import io.element.android.libraries.ui.strings.CommonStrings

@Composable
fun AboutView(
    state: AboutState,
    onElementLegalClick: (ElementLegal) -> Unit,
    onOpenSourceLicensesClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val updateState by AppUpdateManager.state.collectAsState()
    PreferencePage(
        modifier = modifier,
        onBackClick = onBackClick,
        title = stringResource(id = CommonStrings.common_about)
    ) {
        // IM-CtPro：应用内更新入口（检查/下载/安装三态复用同一行，状态见副标题）
        ListItem(
            content = {
                Text("检查更新")
            },
            supportingContent = {
                Text(updateStatusText(updateState, state.versionName, state.versionCode))
            },
            onClick = {
                when (updateState) {
                    is UpdateUiState.Checking, is UpdateUiState.Downloading -> Unit
                    is UpdateUiState.Available -> AppUpdateManager.startDownload(context)
                    is UpdateUiState.ReadyToInstall -> AppUpdateManager.install(context)
                    else -> AppUpdateManager.checkForUpdate(
                        context = context,
                        currentVersionCode = state.versionCode,
                        currentVersionName = state.versionName,
                        manual = true,
                    )
                }
            },
        )
        state.elementLegals.forEach { elementLegal ->
            ListItem(
                content = {
                    Text(stringResource(id = elementLegal.titleRes))
                },
                onClick = { onElementLegalClick(elementLegal) }
            )
        }
        ListItem(
            content = {
                Text(stringResource(id = CommonStrings.common_open_source_licenses))
            },
            onClick = onOpenSourceLicensesClick,
        )
    }
}

@PreviewsDayNight
@Composable
internal fun AboutViewPreview(@PreviewParameter(AboutStatePreviewParam::class) state: AboutState) = ElementPreview {
    AboutView(
        state = state,
        onElementLegalClick = {},
        onOpenSourceLicensesClick = {},
        onBackClick = {},
    )
}
