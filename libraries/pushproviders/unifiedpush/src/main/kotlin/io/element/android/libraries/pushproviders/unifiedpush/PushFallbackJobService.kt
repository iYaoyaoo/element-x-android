/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * 兜底通道：InternalPushService（WS）被系统杀掉后，JobScheduler 每 ≥15 分钟唤醒本服务，
 * 用 since=<上次收到的消息 id> 拉一次 ntfy 缓存（/ntfy/<topic>/json?poll=1），把离线期间的推送补成通知。
 *
 * 与 InternalPushService 共用 PushCursor：
 *  - 游标优选用消息 id（ntfy 的 since=<时间戳> 含边界，会把最后一条反复重发）
 *  - 同 id 只投递一次，避免与前台服务/轮询重复通知
 *
 * 只用框架 API（android.app.job），不依赖 WorkManager；setPersisted(true) + RECEIVE_BOOT_COMPLETED
 * 让任务在重启后由系统恢复。
 */
class PushFallbackJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val appContext = applicationContext
        Thread {
            try {
                runOnce(appContext)
            } catch (_: Throwable) {
                // 兜底任务失败不影响主链路
            }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val JOB_ID = 4210
        private const val INTERVAL_MS = 15L * 60L * 1000L

        /**
         * 兜底任务已存在时不重复 schedule：REGISTER 广播每次 App 启动都会来，
         * 重复 schedule 周期任务可能重置计时，导致 15 分钟兜底被无限推迟。
         */
        fun schedule(context: Context) {
            try {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
                if (js.getPendingJob(JOB_ID) != null) return
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, PushFallbackJobService::class.java))
                    .setPeriodic(INTERVAL_MS)
                    .setPersisted(true)
                    .build()
                js.schedule(job)
            } catch (e: Exception) {
                android.util.Log.w("InternalPush", "schedule fallback job failed: " + e.javaClass.simpleName)
            }
        }

        /** 拉一次 ntfy 缓存并按游标去重投递。JobService 与 AlarmManager 看门狗（PushWatchdogReceiver）共用。 */
        fun runOnce(context: Context) {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(KeepInternalDistributor.PREFS_NAME, Context.MODE_PRIVATE)
            val endpoint = prefs.getString(KeepInternalDistributor.PREF_ENDPOINT, null) ?: return
            val token = prefs.getString(KeepInternalDistributor.PREF_WS_TOKEN, null) ?: return
            if (token.isEmpty() || !endpoint.contains("/ntfy/")) return
            val topic = endpoint.substringAfterLast('/').substringBefore('?')
            val base = endpoint.substringBefore("/ntfy/")
            var url = base + "/ntfy/" + topic + "/json?poll=1"
            val cursor = PushCursor.sinceParam(app)
            if (!cursor.isNullOrEmpty()) url += "&since=" + cursor

            val client = OkHttpClient.Builder()
                .connectTimeout(java.time.Duration.ofSeconds(10))
                .readTimeout(java.time.Duration.ofSeconds(30))
                .build()
            val text = client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (r.isSuccessful) (r.body?.string() ?: "") else ""
            }
            var delivered = 0
            for (line in text.lineSequence()) {
                val s = line.trim()
                if (s.isEmpty()) continue
                try {
                    val obj = JSONObject(s)
                    val event = obj.optString("event")
                    if (event.isNotEmpty() && event != "message") continue
                    val body = obj.optString("message")
                    if (body.isEmpty()) continue
                    val id = obj.optString("id").ifEmpty { null }
                    if (!PushCursor.accept(app, id, obj.optLong("time"))) continue
                    app.sendBroadcast(
                        Intent(KeepInternalDistributor.ACTION_CONNECTOR_MESSAGE)
                            .setPackage(app.packageName)
                            .putExtra(KeepInternalDistributor.EXTRA_TOKEN, token)
                            .putExtra(KeepInternalDistributor.EXTRA_BYTES_MESSAGE, body.toByteArray(Charsets.UTF_8)),
                    )
                    delivered++
                } catch (_: Exception) {
                    // 跳过坏行
                }
            }
            android.util.Log.i("InternalPush", "fallback poll done, delivered=" + delivered)
        }
    }
}
