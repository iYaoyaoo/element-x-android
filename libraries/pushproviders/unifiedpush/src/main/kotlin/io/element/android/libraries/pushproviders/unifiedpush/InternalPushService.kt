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
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException

/**
 * Foreground service holding a persistent connection to our own ntfy server,
 * acting as the delivery leg of the internal UnifiedPush distributor.
 *
 * Two transports, exclusive (never both at once, so a message is never delivered twice):
 *  - WebSocket  <base>/ntfy/<topic>/ws                      (primary, low latency)
 *  - long poll  <base>/ntfy/<topic>/json?poll=1&since=<id>   (fallback when the WS path is broken)
 *
 * Messages received on the device topic are re-broadcast with the standard
 * UnifiedPush connector MESSAGE action, so the whole existing Element X
 * handling chain (parser, push handler, notification) runs unchanged.
 */
class InternalPushService : Service() {
    private var webSocket: WebSocket? = null
    private var pollCall: Call? = null
    private var wsToken: String? = null
    private var currentTopic: String? = null

    /** Consecutive WS failures with no successful handshake in between. */
    private var wsFailures = 0
    private var retry = 0
    private var mode: String = MODE_WS
    private var lastFailureText: String = "-"

    /**
     * Bumped whenever we deliberately drop a socket: every listener callback carries
     * the generation it was created with, so a cancel we asked for can never be
     * reported back as a connection failure. Without this, cancelling a live socket
     * on a repeated REGISTER surfaced as "连接失败[SocketException:-]" and the
     * reconnect it scheduled then cancelled the next socket, i.e. a self-sustaining loop.
     */
    private var generation = 0

    private val handler = Handler(Looper.getMainLooper())

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(java.time.Duration.ofSeconds(15))
        .readTimeout(java.time.Duration.ofSeconds(0))
        // 20s 心跳：检出半开连接（断网/切换网络后 TCP 假活），触发 onFailure 自动重连
        .pingInterval(java.time.Duration.ofSeconds(20))
        .build()

    // Long poll holds the request open briefly; keep a finite read timeout so a
    // stalled TCP connection is detectable instead of hanging forever.
    private val pollClient: OkHttpClient = client.newBuilder()
        .readTimeout(java.time.Duration.ofSeconds(45))
        .pingInterval(java.time.Duration.ofSeconds(0))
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
        try {
            startForegroundInternal()
        } catch (e: Exception) {
            // Android 12+ 可能拒绝后台启动前台服务或类型配额耗尽；直接停掉自己，
            // 交给 15 分钟兜底 Job（PushFallbackJobService），别让进程崩溃。
            android.util.Log.w(TAG, "startForeground refused: " + e.javaClass.simpleName + ":" + (e.message ?: ""))
            stopSelf()
            return START_NOT_STICKY
        }
        // Idempotent: REGISTER may be answered several times per app start, and a
        // second connect() used to cancel() the live socket of the first one.
        if (topic == currentTopic && (webSocket != null || pollCall != null)) {
            return START_STICKY
        }
        currentTopic = topic
        handler.removeCallbacksAndMessages(null)
        dropWebSocket()
        dropPoll()
        retry = 0
        wsFailures = 0
        mode = MODE_WS
        updateNotification("推送连接中…")
        connectWs(topic)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dropWebSocket()
        dropPoll()
        super.onDestroy()
    }

    /**
     * Android 15+ 对 dataSync 等前台服务有 6h/24h 配额：到期后系统回调这里，
     * 几秒内不 stopSelf 就会抛 ForegroundServiceDidNotStopInTimeException 崩溃。
     * 目前主用 remoteMessaging（无配额），这里兜底任何类型的超时。
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        android.util.Log.w(TAG, "FGS timeout type=" + fgsType + ", stopSelf")
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        android.util.Log.w(TAG, "FGS timeout, stopSelf")
        stopSelf()
    }

    // ---------------------------------------------------------------- WebSocket

    private fun connectWs(topic: String) {
        val endpoint = prefs().getString(KeepInternalDistributor.PREF_ENDPOINT, null) ?: return
        if (webSocket != null) return
        // ntfy 订阅端点格式：<topic>/ws（topic 在路径里，不是 ?topic= 参数）；
        // since 用消息 id（排他）或时间戳。首次连接不带 since，重连带游标续传。
        // 基址从已保存的端点推导（https://<domain>），域名不进源码。
        val base = endpoint.substringBefore("/ntfy/")
        var url = base + "/ntfy/" + topic + "/ws"
        val cursor = PushCursor.sinceParam(this)
        if (!cursor.isNullOrEmpty()) {
            url += "?since=" + cursor
        }
        val myGen = ++generation
        android.util.Log.i(TAG, "WS connect gen=" + myGen + " url=" + url)
        webSocket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (myGen != generation) return
                    retry = 0
                    wsFailures = 0
                    // A pending reconnect must never fire while the socket is healthy.
                    handler.removeCallbacksAndMessages(null)
                    updateNotification("推送已连接")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (myGen != generation) return
                    deliver(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (myGen != generation) return
                    this@InternalPushService.webSocket = null
                    val code = response?.code?.toString() ?: "-"
                    val detail = (t.message ?: "").take(48)
                    lastFailureText = t.javaClass.simpleName +
                        (if (detail.isEmpty()) "" else ":" + detail) + "|" + code
                    wsFailures++
                    android.util.Log.w(TAG, "WS onFailure(" + lastFailureText + ") gen=" + myGen, t)
                    updateNotification("连接失败[" + lastFailureText + "]重试" + (retry + 1))
                    if (wsFailures >= WS_FALLBACK_AFTER) {
                        switchToPoll(topic)
                    } else {
                        scheduleWsReconnect(topic)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (myGen != generation) return
                    this@InternalPushService.webSocket = null
                    android.util.Log.i(TAG, "WS closed code=" + code + " reason=" + reason)
                    scheduleWsReconnect(topic)
                }
            },
        )
    }

    private fun scheduleWsReconnect(topic: String) {
        retry = (retry + 1).coerceAtMost(6)
        // 1s 起步指数退避（上限 60s）：尽快自愈，也尽快把问题暴露出来
        val delaySeconds = if (retry <= 3) (1L shl retry) else 60L
        handler.postDelayed({ if (mode == MODE_WS) connectWs(topic) }, delaySeconds * 1000L)
    }

    /** Cancel the socket on purpose; invalidate its callbacks first so it cannot report a failure. */
    private fun dropWebSocket() {
        val ws = webSocket
        webSocket = null
        generation++
        ws?.cancel()
    }

    // ---------------------------------------------------------------- long poll

    private fun switchToPoll(topic: String) {
        if (mode == MODE_POLL) return
        mode = MODE_POLL
        android.util.Log.w(TAG, "WS 连续失败 " + wsFailures + " 次，切长轮询（" + lastFailureText + "）")
        dropWebSocket()
        retry = 0
        updateNotification("WS 不通[" + lastFailureText + "]，改长轮询")
        pollOnce(topic)
    }

    private fun pollOnce(topic: String) {
        if (mode != MODE_POLL) return
        val endpoint = prefs().getString(KeepInternalDistributor.PREF_ENDPOINT, null) ?: return
        if (pollCall != null) return
        val base = endpoint.substringBefore("/ntfy/")
        var url = base + "/ntfy/" + topic + "/json?poll=1"
        val cursor = PushCursor.sinceParam(this)
        if (!cursor.isNullOrEmpty()) {
            url += "&since=" + cursor
        }
        val call = pollClient.newCall(Request.Builder().url(url).build())
        pollCall = call
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (pollCall !== call) return
                    pollCall = null
                    retry = (retry + 1).coerceAtMost(6)
                    updateNotification("轮询失败[" + e.javaClass.simpleName + "]重试" + retry)
                    android.util.Log.w(TAG, "poll onFailure", e)
                    handler.postDelayed({ pollOnce(topic) }, backoffMs())
                }

                override fun onResponse(call: Call, response: Response) {
                    if (pollCall !== call) {
                        response.close()
                        return
                    }
                    pollCall = null
                    var delayMs = POLL_IDLE_MS
                    try {
                        response.use { r ->
                            if (r.isSuccessful) {
                                val body = r.body?.string() ?: ""
                                body.lineSequence().forEach { line ->
                                    if (line.isNotBlank()) deliver(line)
                                }
                                retry = 0
                                // 不管这批有没有新消息，都刷新状态文案（否则 429 的旧文案会一直挂着）
                                updateNotification("轮询已连接")
                            } else {
                                retry = (retry + 1).coerceAtMost(6)
                                // 429 等带 Retry-After：按服务端要求的间隔退避，别撞限流
                                val retryAfterMs = r.header("Retry-After")
                                    ?.toLongOrNull()
                                    ?.coerceIn(1L, 600L)
                                    ?.times(1000L) ?: 0L
                                delayMs = maxOf(backoffMs(), retryAfterMs)
                                updateNotification("轮询失败[HTTP " + r.code + "]重试" + retry)
                                android.util.Log.w(TAG, "poll HTTP " + r.code + " retryAfterMs=" + delayMs)
                            }
                        }
                    } catch (e: Exception) {
                        retry = (retry + 1).coerceAtMost(6)
                        delayMs = backoffMs()
                        updateNotification("轮询失败[" + e.javaClass.simpleName + "]重试" + retry)
                        android.util.Log.w(TAG, "poll read failed", e)
                    }
                    handler.postDelayed({ pollOnce(topic) }, delayMs)
                }
            },
        )
    }

    private fun dropPoll() {
        val call = pollCall
        pollCall = null
        call?.cancel()
    }

    private fun backoffMs(): Long {
        val seconds = if (retry <= 3) (1L shl retry) else 60L
        return seconds * 1000L
    }

    // ---------------------------------------------------------------- delivery

    /** @return true when the line carried a new message we broadcast. */
    private fun deliver(text: String): Boolean {
        return try {
            val obj = JSONObject(text)
            // /ws lines carry event=message; /json lines have no event field at all.
            val event = obj.optString("event")
            if (event.isNotEmpty() && event != "message") return false
            val body = obj.optString("message")
            if (body.isEmpty()) return false
            val id = obj.optString("id").ifEmpty { null }
            val time = obj.optLong("time")
            // 统一游标去重：同一条消息（同 id）无论被 WS / 轮询 / 兜底 重复拉到，只投递一次
            if (!PushCursor.accept(this, id, time)) return false
            val broadcastIntent = Intent(KeepInternalDistributor.ACTION_CONNECTOR_MESSAGE)
                .setPackage(packageName)
                .putExtra(KeepInternalDistributor.EXTRA_TOKEN, wsToken)
                .putExtra(KeepInternalDistributor.EXTRA_BYTES_MESSAGE, body.toByteArray(Charsets.UTF_8))
            sendBroadcast(broadcastIntent)
            true
        } catch (_: Exception) {
            // Ignore malformed lines, the stream keeps flowing.
            false
        }
    }

    // ---------------------------------------------------------------- plumbing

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
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14+：remoteMessaging 是消息类前台服务的专用类型，无 6h/24h 配额；
            // 旧版 dataSync 在 Android 15+（targetSdk 35+）每 24h 只允许 6h，常驻连接必超时崩溃。
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else if (Build.VERSION.SDK_INT >= 29) {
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

        private const val TAG = "InternalPush"
        private const val MODE_WS = "ws"
        private const val MODE_POLL = "poll"

        /** After this many consecutive failed handshakes the WS path is assumed broken. */
        private const val WS_FALLBACK_AFTER = 2
        private const val POLL_IDLE_MS = 5000L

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
                android.util.Log.w(TAG, "start service deferred: " + e.javaClass.simpleName)
            }
        }
    }
}
