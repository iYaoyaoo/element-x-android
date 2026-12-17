/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.preferences.impl.about

import kotlinx.collections.immutable.ImmutableList

data class AboutState(
    val elementLegals: ImmutableList<ElementLegal>,
    // IM-CtPro：关于页「检查更新」显示当前版本（默认值保持预览/测试构造兼容）
    val versionName: String = "",
    val versionCode: Long = 0L,
)
