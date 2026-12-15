/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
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
                }
            }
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

        fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private fun randomToken(): String {
            val bytes = ByteArray(10)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
