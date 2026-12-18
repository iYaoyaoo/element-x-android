import config.BuildTimeConfig
import extension.buildConfigFieldStr
import extension.testCommonDependencies

/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2022-2024 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

plugins {
    id("io.element.android-compose-library")
    id("kotlin-parcelize")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.element.android.libraries.matrix.api"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        buildConfigField(
            name = "OAUTH_CLIENT_URI_PATH",
            type = "String",
            value = BuildTimeConfig.OAUTH_CLIENT_URL_PATH?.let { "\"$it\"" } ?: "null",
        )
        // IM-CtPro（build-36 / v1.0.7）：OAuth 动态客户端注册元数据必须与回调 scheme 自洽——
        // continuwuity 校验：logo/policy/tos 的域名必须是 client_uri 域名的子域，且 native 私用 scheme
        //（本应用固定为 io.element.android，见 login_redirect_scheme）必须以 client_uri 域名的反向域名
        //（io.element）开头。因此这里固定用 element.io 兜底，不再跟随 BuildTimeConfig.URL_* 的 GitHub 链接
        //（关于页/隐私政策链接仍由 features/preferences 的 BuildConfig 指向 GitHub，不受影响）。
        buildConfigFieldStr(
            name = "CLIENT_URI",
            value = "https://element.io"
        )
        buildConfigFieldStr(
            name = "LOGO_URI",
            value = "https://element.io/mobile-icon.png"
        )
        buildConfigFieldStr(
            name = "TOS_URI",
            value = "https://element.io/acceptable-use-policy-terms"
        )
        buildConfigFieldStr(
            name = "POLICY_URI",
            value = "https://element.io/privacy"
        )
    }
}

dependencies {
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.architecture)
    implementation(projects.services.analytics.api)
    implementation(projects.libraries.sessionStorage.api)

    testCommonDependencies(libs)
    testImplementation(projects.libraries.matrix.test)
}
