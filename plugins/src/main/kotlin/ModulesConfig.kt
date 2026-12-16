/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

import config.AnalyticsConfig
import config.BuildTimeConfig
import config.PushProvidersConfig

object ModulesConfig {
    val pushProvidersConfig = PushProvidersConfig(
        includeFirebase = BuildTimeConfig.PUSH_CONFIG_INCLUDE_FIREBASE,
        includeUnifiedPush = BuildTimeConfig.PUSH_CONFIG_INCLUDE_UNIFIED_PUSH,
    )

    fun analyticsConfig(@Suppress("UNUSED_PARAMETER") isEnterpriseBuild: Boolean): AnalyticsConfig {
        // IM-CtPro 自用定制：不启用任何第三方统计或崩溃上报（PostHog / Sentry 均不打包）：
        // DI 绑定 NoopAnalyticsService，「共享分析数据」开关恒为关闭，不向 Element 或任何第三方发送数据。
        return AnalyticsConfig.Disabled
    }
}
