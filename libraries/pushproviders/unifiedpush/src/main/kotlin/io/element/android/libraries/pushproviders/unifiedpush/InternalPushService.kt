/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/**
 * Foreground service holding a persistent WebSocket connection to our own ntfy
 * server, acting as the delivery leg of the internal UnifiedPush distributor.
 *
 * Messages received on the device topic are re-broadcast with the standard
 * UnifiedPush connector MESSAGE action, so the whole existing Element X
 * handling chain (parser, push handler, notification) runs unchanged.
 */
class InternalPushService : Service() {
    private var webSocket: WebSocket? = null
    private var wsToken: String? = null
    private var currentTopic: String? = null
    private var retry = 0
    private val handler = Handler(Looper.getMainLooper())

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(java.time.Duration.ofSeconds(15))
        .readTimeout(java.time.Duration.ofSeconds(0))
        // 20s 心跳：检出半开连接（断网/切换网络后 TCP 假活），触发 onFailure 自动重连
        .pingInterval(java.time.Duration.ofSeconds(20))
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(KeepInternalDistributor.EXTRA_TOKEN)?.let { token ->
            prefs().edit().putString(KeepInternalDistributor.PREF_WS_TOKEN, token).apply()
        }
        wsToken = prefs().getString(KeepInternalDistributor.PREF_WS_TOKEN, null)
        val endpoint = prefs().getString(KeepInternalDistributor.PREF_ENDPOINT, null)
        if (wsToken.isNullOrEmpty() || endpoint.isNullOrEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val topic = endpoint.substringAfterLast('/').substringBefore('?')
        currentTopic = topic
        startForegroundInternal()
        updateNotification("推送连接中…")
        handler.removeCallbacksAndMessages(null)
        connect(topic)
        return START_STICKY
    }

    override fun onDestroy() {
        webSocket?.cancel()
        webSocket = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun connect(topic: String) {
        val endpoint = prefs().getString(KeepInternalDistributor.PREF_ENDPOINT, null) ?: return
        // ntfy 订阅端点格式：<topic>/ws（topic 在路径里，不是 ?topic= 参数）；
        // since 只接受 unix 时间戳/时长/all。首次连接不带 since，重连带上次时间戳续传。
        // 基址从已保存的端点推导（https://<domain>），域名不进源码。
        val base = endpoint.substringBefore("/ntfy/")
        var url = base + "/ntfy/" + topic + "/ws"
        val lastTs = prefs().getLong(PREF_LAST_TS, 0L)
        if (lastTs > 0L) {
            url += "?since=" + lastTs
        }
        val request = Request.Builder().url(url).build()
        webSocket?.cancel()
        webSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    retry = 0
                    updateNotification("推送已连接")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val obj = JSONObject(text)
                        if (obj.optString("event") != "message") return
                        val body = obj.optString("message")
                        if (body.isNullOrEmpty()) return
                        obj.optLong("time").takeIf { it > 0 }?.let {
                            prefs().edit().putLong(PREF_LAST_TS, it).apply()
                        }
                        val broadcastIntent = Intent(KeepInternalDistributor.ACTION_CONNECTOR_MESSAGE)
                            .setPackage(packageName)
                            .putExtra(KeepInternalDistributor.EXTRA_TOKEN, wsToken)
                            .putExtra(KeepInternalDistributor.EXTRA_BYTES_MESSAGE, body.toByteArray(Charsets.UTF_8))
                        sendBroadcast(broadcastIntent)
                    } catch (_: Exception) {
                        // Ignore malformed lines, the stream keeps flowing.
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val code = response?.code?.toString() ?: "-"
                    updateNotification("连接失败[" + t.javaClass.simpleName + ":" + code + "]重试" + (retry + 1))
                    android.util.Log.w("InternalPush", "WS onFailure: " + t, t)
                    scheduleReconnect(topic)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    scheduleReconnect(topic)
                }
            },
        )
    }

    private fun scheduleReconnect(topic: String) {
        retry = (retry + 1).coerceAtMost(6)
        val delaySeconds = 5L shl retry
        handler.postDelayed({ connect(topic) }, delaySeconds * 1000L)
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val n = Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("IM")
                .setContentText(text)
                .setOngoing(true)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .build()
            nm.notify(NOTIFICATION_ID, n)
        } catch (_: Exception) {
        }
    }

    private fun startForegroundInternal() {
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("IM")
            .setContentText("推送连接保持中")
            .setOngoing(true)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
        val notification: Notification = builder.build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "推送连接", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun prefs() = getSharedPreferences(KeepInternalDistributor.PREFS_NAME, MODE_PRIVATE)

    companion object {
        const val CHANNEL_ID = "internal_push_service"
        const val PREF_LAST_TS = "last_message_ts"
        const val NOTIFICATION_ID = 4201

        fun start(context: android.content.Context, token: String) {
            val intent = Intent(context, InternalPushService::class.java)
                .putExtra(KeepInternalDistributor.EXTRA_TOKEN, token)
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // 后台启动 FGS 可能被系统拒绝（Android 12+ 限制）；
                // START_STICKY 与下次 App 前台时 KeepInternalDistributor 的 REGISTER 会再触发。
                android.util.Log.w("InternalPush", "start service deferred: " + e.javaClass.simpleName)
            }
        }
    }
}
