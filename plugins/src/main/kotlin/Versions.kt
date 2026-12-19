/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2022-2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

import org.gradle.api.JavaVersion
import org.gradle.jvm.toolchain.JavaLanguageVersion

/**
 * IM-CtPro 自有版本号（与上游 Element X 的 CalVer 脱钩，fork 自维护）。
 *
 * 规则：
 *  - VERSION_NAME：主.次.修订（语义化），按开发进度人工递增；当前 1.0.8（build-37 起）。
 *  - VERSION_CODE：内部单调递增序号，从 21_000_000 起步，每次发版 +1。
 *    app/build.gradle.kts 会把它乘以 10 再加 ABI 码（arm64-v8a=2），
 *    因此 arm64 APK 实际 versionCode = 210_000_082，必须始终大于上一版才能覆盖安装。
 */
object Versions {
    const val VERSION_CODE = 21_000_008
    const val VERSION_NAME = "1.0.8"

    /**
     * Compile SDK version. Must be updated when a new Android version is released.
     * When updating COMPILE_SDK, please also update BUILD_TOOLS_VERSION.
     */
    const val COMPILE_SDK = 37

    /**
     * Compile SDK minor version. Some AndroidX libraries require a minimum minor API level.
     */
    const val COMPILE_SDK_MINOR = 1

    /**
     * Build tools version. Must be kept in sync with COMPILE_SDK.
     * The value is used by the release script.
     */
    @Suppress("unused")
    private const val BUILD_TOOLS_VERSION = "37.0.0"

    /**
     * Target SDK version. Should be kept up to date with COMPILE_SDK.
     */
    const val TARGET_SDK = 37

    /**
     * Minimum SDK version for FOSS builds.
     */
    private const val MIN_SDK_FOSS = 24

    /**
     * Minimum SDK version for Enterprise builds.
     */
    private const val MIN_SDK_ENTERPRISE = 33

    /**
     * minSdkVersion that will be set in the Android Manifest.
     */
    fun minSdk(isEnterpriseBuild: Boolean) = if (isEnterpriseBuild) MIN_SDK_ENTERPRISE else MIN_SDK_FOSS

    /**
     * Java version used for compilation.
     * Update this value when you want to use a newer Java version.
     */
    private const val JAVA_VERSION = 21

    val javaVersion: JavaVersion = JavaVersion.toVersion(JAVA_VERSION)
    val javaLanguageVersion: JavaLanguageVersion = JavaLanguageVersion.of(JAVA_VERSION)

    // Perform some checks on the values to avoid releasing with bad values
    init {
        require(BUILD_TOOLS_VERSION.startsWith(COMPILE_SDK.toString())) { "When updating COMPILE_SDK, please also update BUILD_TOOLS_VERSION" }
    }
}
