/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2023 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.pushproviders.unifiedpush

import android.content.Context

/**
 * 推送投递游标（WS / 长轮询 / 兜底 Job 共用一套，进程内串行去重）。
 *
 * ntfy 的 `since=<时间戳>` 是「含边界」的：since=lastTs 会把上次那条消息再返回一遍，
 * 轮询/兜底每次都重发同一通知（用户看到“反复通知”）。而 `since=<消息 id>` 是排他的
 * （只返回该 id 之后的消息），且同秒多条消息也不会漏。
 *
 * 因此：优先用消息 id 作为 since 游标；每条消息投递前都过 [accept]，同 id 只放行一次
 * （同时防止 WS 与轮询/兜底并发时重复投递）。
 */
object PushCursor {
    private const val PREF_LAST_ID = "last_message_id"
    private const val PREF_LAST_TS = "last_message_ts"

    /** 判断是否应投递，并推进游标。返回 true 表示新消息，false 表示已投递过/旧消息。 */
    @Synchronized
    fun accept(context: Context, id: String?, time: Long): Boolean {
        val prefs = context.getSharedPreferences(KeepInternalDistributor.PREFS_NAME, Context.MODE_PRIVATE)
        val lastId = prefs.getString(PREF_LAST_ID, null)
        val lastTs = prefs.getLong(PREF_LAST_TS, 0L)
        if (!id.isNullOrEmpty() && id == lastId) return false
        // 旧版本只存了时间戳（since=ts 含边界）：跳过 <= lastTs 的老消息，避免升级后补发一条重复
        if (lastId.isNullOrEmpty() && lastTs > 0L && time > 0L && time <= lastTs) return false
        val e = prefs.edit()
        if (time > 0L) e.putLong(PREF_LAST_TS, time)
        if (!id.isNullOrEmpty()) e.putString(PREF_LAST_ID, id)
        e.apply()
        return true
    }

    /** 下一次请求用的 since 参数值：优先消息 id（排他），没有则退回时间戳。 */
    fun sinceParam(context: Context): String? {
        val prefs = context.getSharedPreferences(KeepInternalDistributor.PREFS_NAME, Context.MODE_PRIVATE)
        val lastId = prefs.getString(PREF_LAST_ID, null)
        if (!lastId.isNullOrEmpty()) return lastId
        val ts = prefs.getLong(PREF_LAST_TS, 0L)
        return if (ts > 0L) ts.toString() else null
    }
}
