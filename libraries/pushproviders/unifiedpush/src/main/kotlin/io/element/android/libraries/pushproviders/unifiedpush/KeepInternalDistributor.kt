/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import java.security.SecureRandom

/**
 * Internal UnifiedPush distributor for this application.
 *
 * When the user selects this app itself as the push distributor ("内置推送"),
 * this receiver handles the distributor REGISTER action: it allocates a topic
 * on our own ntfy server, starts [InternalPushService] (foreground WebSocket),
 * and answers the registration with the standard connector NEW_ENDPOINT
 * broadcast so that the whole existing Element X flow (gateway resolution and
 * pusher registration on the homeserver) runs unchanged.
 *
 * Extra field names mirror UnifiedPush android-connector Constants.kt (they are
 * `internal` there, so the string values are pinned here):
 * token = "token", endpoint = "endpoint", bytesMessage = "bytesMessage".
 */
class KeepInternalDistributor : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_DISTRIBUTOR_REGISTER -> {
                val token = intent.getStringExtra(EXTRA_TOKEN) ?: return
                // 域名不进源码：REGISTER 的 message_for_distrib 携带 sessionId（@user:domain），
                // 推送基址从会话的服务器域名动态推导，与登录的 homeserver 同源同域。
                val sessionId = intent.getStringExtra(EXTRA_MESSAGE_FOR_DISTRIB) ?: return
                val domain = sessionId.substringAfter(':').substringBefore(':').trim()
                if (domain.isEmpty()) return
                val prefs = prefs(context)
                var topic = prefs.getString(PREF_TOPIC, null)
                if (topic.isNullOrEmpty()) {
                    topic = "up" + randomToken()
                    prefs.edit().putString(PREF_TOPIC, topic).apply()
                }
                // 推送端点固定走 8443：443 被腾讯云「未备案域名」检查阻断（HTTP 302 webblock /
                // TLS 握手被 RST），8443 实测放行。只写端口，域名仍从会话动态推导。
                val endpoint = "https://" + domain + PUSH_PORT_SUFFIX + "/ntfy/" + topic + "?up=1"
                prefs.edit()
                    .putString(PREF_ENDPOINT, endpoint)
                    .putString(PREF_WS_TOKEN, token)
                    .apply()
                // Start the foreground service holding the WebSocket connection.
                InternalPushService.start(context, token)
                // 兜底：WS 被系统杀掉后由 JobScheduler 每 ≥15 分钟补拉 ntfy 缓存（PushFallbackJobService）
                PushFallbackJobService.schedule(context)
                // 兜底 2（build-32）：AlarmManager 看门狗每 ~5 分钟检查一次健康状态，不健康就直接补拉 ntfy 缓存
                PushWatchdog.schedule(context)
                // 请求忽略电池优化（Doze 白名单）：Android 息屏进入 Doze 后会切断后台网络/休眠 CPU，
                // 常驻 WS 会"服务端看还连着、手机却收不到"，必须加白名单才能保持推送实时。
                ensureBatteryOptimizationExemption(context)
                // Answer the registration with the standard connector NEW_ENDPOINT action.
                val answer = Intent(ACTION_CONNECTOR_NEW_ENDPOINT)
                    .setPackage(context.packageName)
                    .putExtra(EXTRA_TOKEN, token)
                    .putExtra(EXTRA_ENDPOINT, endpoint)
                context.sendBroadcast(answer)
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                // After a reboot, restore the persistent connection if it was configured.
                val prefs = prefs(context)
                val endpoint = prefs.getString(PREF_ENDPOINT, null)
                val token = prefs.getString(PREF_WS_TOKEN, null)
                if (!endpoint.isNullOrEmpty() && !token.isNullOrEmpty()) {
                    InternalPushService.start(context, token)
                    PushFallbackJobService.schedule(context)
                    PushWatchdog.schedule(context)
                }
            }
        }
    }

    /**
     * 请求「忽略电池优化」（Doze 白名单）。系统会弹一次确认框（"是否允许忽略电池优化？"），
     * 用户点「允许」后：息屏进入 Doze 时仍允许本应用使用网络与 CPU，常驻 WS 不会被挂起。
     * 只在应用处于前台时弹（后台启动 Activity 会被系统拦截），每 6 小时最多提醒一次。
     */
    private fun ensureBatteryOptimizationExemption(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(context.packageName)) return
            val prefs = prefs(context)
            val now = System.currentTimeMillis()
            val lastAsk = prefs.getLong(PREF_LAST_BATTERY_ASK, 0L)
            if (now - lastAsk < 6L * 60L * 60L * 1000L) return
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            if (info.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
            prefs.edit().putLong(PREF_LAST_BATTERY_ASK, now).apply()
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + context.packageName),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            android.util.Log.w("InternalPush", "battery optimization request failed: " + e.javaClass.simpleName)
        }
    }

    companion object {
        // Values pinned from UnifiedPush android-connector Constants.kt (internal there).
        const val ACTION_DISTRIBUTOR_REGISTER = "org.unifiedpush.android.distributor.REGISTER"
        const val ACTION_CONNECTOR_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_CONNECTOR_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_BYTES_MESSAGE = "bytesMessage"
        const val EXTRA_MESSAGE_FOR_DISTRIB = "message"

        /** 推送通道端口：443 被未备案阻断，8443 放行。见 endpoint 拼接处注释。 */
        const val PUSH_PORT_SUFFIX = ":8443"

        const val PREFS_NAME = "internal_push_distributor"
        const val PREF_TOPIC = "topic"
        const val PREF_ENDPOINT = "endpoint"
        const val PREF_WS_TOKEN = "ws_token"
        const val PREF_LAST_BATTERY_ASK = "last_battery_ask"

        fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private fun randomToken(): String {
            val bytes = ByteArray(10)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
