/*
 * Copyright (c) 2026 IM-CtPro fork.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * AlarmManager 看门狗（build-32）：
 *
 * JobScheduler 的 15 分钟兜底在 Doze / 厂商省电下会被推迟很久；这里用
 * [AlarmManager.setAndAllowWhileIdle]（Doze 下仍允许唤醒，系统限制约每 9 分钟一次）
 * 每 5 分钟触发一次 [PushWatchdogReceiver]：
 *  - 健康（WS 已握手 / 轮询成功）时只重排下一次闹钟，不发网络请求；
 *  - 不健康（进程被系统杀掉、WS 断开、轮询失败）时直接拉一次 ntfy 缓存补通知，
 *    并尝试把 [InternalPushService] 拉起来（后台限制下可能被拒，已内部 catch）。
 *
 * 闹钟本身不依赖进程存活：进程被杀后由系统在到点时启动本接收器。force-stop 后不会触发（系统语义）。
 */
object PushWatchdog {
    const val ACTION = "io.element.android.x.internal.push.WATCHDOG"
    private const val REQUEST_CODE = 4211
    private const val INTERVAL_MS = 5L * 60L * 1000L

    fun schedule(context: Context) {
        try {
            val app = context.applicationContext
            val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(app, PushWatchdogReceiver::class.java).setAction(ACTION)
            val pendingIntent = PendingIntent.getBroadcast(
                app,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val triggerAt = SystemClock.elapsedRealtime() + INTERVAL_MS
            try {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
            } catch (_: SecurityException) {
                // 个别 ROM 对 allow-while-idle 有限制时退回普通闹钟（Doze 下可能被合并，聊胜于无）
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
            }
        } catch (e: Exception) {
            android.util.Log.w("InternalPush", "schedule watchdog failed: " + e.javaClass.simpleName)
        }
    }
}

class PushWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pendingResult = goAsync()
        Thread {
            try {
                if (!InternalPushService.isHealthy()) {
                    android.util.Log.w("InternalPush", "watchdog: connection unhealthy, fallback poll + restart service")
                    try {
                        PushFallbackJobService.runOnce(app)
                    } catch (_: Throwable) {
                    }
                    // 尝试把常驻服务拉起来（Android 12+ 后台启动 FGS 可能被拒，start() 内部已 catch）
                    val token = app.getSharedPreferences(KeepInternalDistributor.PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(KeepInternalDistributor.PREF_WS_TOKEN, null)
                    if (!token.isNullOrEmpty()) {
                        InternalPushService.start(app, token)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                PushWatchdog.schedule(app)
                try {
                    pendingResult.finish()
                } catch (_: Throwable) {
                }
            }
        }.start()
    }
}
