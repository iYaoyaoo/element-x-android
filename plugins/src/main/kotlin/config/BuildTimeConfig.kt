/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package config

object BuildTimeConfig {
    const val APPLICATION_ID = "io.element.android.x"
    const val APPLICATION_NAME = "IM-CtPro"
    val METADATA_HOST_REVERSED: String? = null
    val OAUTH_CLIENT_URL_PATH: String? = "apps/android"
    // 关于页/Matrix API 的官网与条款链接全部指向自己的仓库（不再用 element.io 兜底）
    val URL_WEBSITE: String? = "https://github.com/iYaoyaoo/element-x-android"
    val URL_LOGO: String? = null
    val URL_COPYRIGHT: String? = "https://github.com/iYaoyaoo/element-x-android/blob/develop/README.md"
    val URL_ACCEPTABLE_USE: String? = "https://github.com/iYaoyaoo/element-x-android/blob/develop/PRIVACY.md"
    val URL_PRIVACY: String? = "https://github.com/iYaoyaoo/element-x-android/blob/develop/PRIVACY.md"
    // 自建隐私与反馈说明（本仓库 PRIVACY.md）；不依赖构建期域名注入
    val URL_POLICY: String? = "https://github.com/iYaoyaoo/element-x-android/blob/develop/PRIVACY.md"
    val SERVICES_MAPTILER_BASE_URL: String? = null
    val SERVICES_MAPTILER_APIKEY: String? = null
    val SERVICES_MAPTILER_LIGHT_MAPID: String? = null
    val SERVICES_MAPTILER_DARK_MAPID: String? = null
    val SERVICES_POSTHOG_HOST: String? = null
    val SERVICES_POSTHOG_APIKEY: String? = null
    val SERVICES_SENTRY_DSN: String? = null
    val SERVICES_SENTRY_DSN_RUST: String? = null
    // 「报告问题」默认地址留空：由 DefaultBugReporterUrlProvider 按登录会话域名动态推导
    // https://<homeserver-domain>:8443/feedback/api/submit（自建 feedback 服务），不再发往 rageshakes.element.io。
    val BUG_REPORT_URL: String? = null
    val BUG_REPORT_APP_NAME: String? = "im-ctpro"
    const val PUSH_CONFIG_INCLUDE_FIREBASE: Boolean = false
    const val PUSH_CONFIG_INCLUDE_UNIFIED_PUSH: Boolean = true
    val PUSHER_APP_ID_RELEASE: String? = null
    val PUSHER_APP_ID_DEBUG: String? = null
    val PUSHER_APP_ID_NIGHTLY: String? = null
    const val ELEMENT_LINKS_ENABLED: Boolean = true
    const val ELEMENT_MOBILE_LINK_PATH: String = "/element/"
    const val MATRIX_SCHEME_LINKS_ENABLED: Boolean = false
}
