package com.studyontv.runtime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.studyontv.host.HostBridge
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * 设备端学习徽章轻量聚合接口（托管于 `:runtime`，免重装主包即可给 TV/平板答题页右上角提供跨天累计数据）：
 * - 只读访问 WAL 模式 `studyontv.db`，严格按 `active_child` 隔离多孩子数据；
 * - 返回当前孩子的累计答题数与近 7 天答题/正确率，与页面已有的 `state.study` 合并计算 5 枚孩子学习徽章；
 * - 另提供家长端交流群徽章与引导弹窗的设备级持久化接口，避免远程随机端口或换设备后重复弹窗。
 */
object RuntimeDeviceBadges {
    const val ROUTE = "/api/runtime-ext/device/badges"
    const val COMMUNITY_ROUTE = "/api/runtime-ext/community-badge"
    const val KV_COMMUNITY_BADGE = "rt_community_badge_v1"
    private const val DB_NAME = "studyontv.db"

    data class AnswerEvent(
        val type: String,
        val ts: Long,
        val correct: Boolean = false,
        val legacyTotal: Int = 0,
        val legacyCorrect: Int = 0
    )

    fun handleApi(request: RuntimeApiRequest, kernel: OsKernel?): RuntimeApiResponse? {
        if ((!request.isDevice && !request.isParent) || request.method != "GET" || request.path != ROUTE) return null
        val ctx = kernel?.appContext ?: return RuntimeApiResponse(503, """{"ok":false,"error":"kernel_not_attached"}""")
        return try {
            val payload = queryFromDatabase(ctx, System.currentTimeMillis())
            RuntimeApiResponse(200, payload.toString())
        } catch (t: Throwable) {
            kernel.log("warn", "DeviceBadges", "failed: ${t.javaClass.simpleName}: ${t.message ?: ""}")
            RuntimeApiResponse(500, JSONObject().put("ok", false).put("error", "device_badges_failed").toString())
        }
    }

    /** 家长端交流群徽章与引导状态读写，跨随机远程端口与多端共享，避免反复弹窗。 */
    fun handleCommunityBadgeApi(
        request: RuntimeApiRequest,
        bridge: HostBridge?,
        nowMs: Long = System.currentTimeMillis()
    ): RuntimeApiResponse? {
        if (request.path != COMMUNITY_ROUTE) return null
        if (!request.isParent) return RuntimeApiResponse(403, """{"ok":false,"error":"forbidden"}""")
        if (bridge == null) return RuntimeApiResponse(503, """{"ok":false,"error":"runtime_not_ready"}""")
        return when (request.method) {
            "GET" -> RuntimeApiResponse(200, readCommunityState(bridge).toString())
            "PUT" -> {
                val body = try {
                    JSONObject(request.body.ifBlank { "{}" })
                } catch (_: Exception) {
                    return RuntimeApiResponse(400, """{"ok":false,"error":"invalid_json"}""")
                }
                val prev = readCommunityState(bridge)
                val joined = prev.optBoolean("joined", false) || body.optBoolean("joined", false)
                val prevJoinedAt = prev.optLong("joinedAt", 0L)
                val reqJoinedAt = body.optLong("joinedAt", 0L)
                val joinedAt = when {
                    !joined -> 0L
                    prevJoinedAt > 0L -> prevJoinedAt
                    reqJoinedAt > 0L -> reqJoinedAt
                    else -> nowMs
                }
                val dismissed = prev.optBoolean("dismissed", false) || joined || body.optBoolean("dismissed", false)
                val prevDismissedAt = prev.optLong("dismissedAt", 0L)
                val dismissedAt = when {
                    !dismissed -> 0L
                    prevDismissedAt > 0L -> prevDismissedAt
                    else -> nowMs
                }
                val next = JSONObject()
                    .put("ok", true)
                    .put("joined", joined)
                    .put("joinedAt", joinedAt)
                    .put("dismissed", dismissed)
                    .put("dismissedAt", dismissedAt)
                bridge.kvSet(KV_COMMUNITY_BADGE, next.toString(), childScoped = false)
                RuntimeApiResponse(200, next.toString())
            }
            else -> RuntimeApiResponse(405, """{"ok":false,"error":"method_not_allowed"}""")
        }
    }

    private fun readCommunityState(bridge: HostBridge): JSONObject {
        val raw = try {
            bridge.kvGet(KV_COMMUNITY_BADGE, childScoped = false)
        } catch (_: Throwable) {
            ""
        }
        val obj = try {
            if (raw.isNotBlank()) JSONObject(raw) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
        val joined = obj.optBoolean("joined", false)
        val joinedAt = if (joined) obj.optLong("joinedAt", 0L).coerceAtLeast(0L) else 0L
        val dismissed = obj.optBoolean("dismissed", false) || joined
        val dismissedAt = if (dismissed) obj.optLong("dismissedAt", 0L).coerceAtLeast(0L) else 0L
        return JSONObject()
            .put("ok", true)
            .put("joined", joined)
            .put("joinedAt", joinedAt)
            .put("dismissed", dismissed)
            .put("dismissedAt", dismissedAt)
    }

    private fun queryFromDatabase(ctx: Context, nowMs: Long): JSONObject {
        val dbFile = ctx.getDatabasePath(DB_NAME)
        if (!dbFile.isFile) return summarize(emptyList(), weekStartMs(nowMs, TimeZone.getDefault()), "")
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            val activeChild = readKv(db, "active_child")
            val tz = resolveTimeZone(readChildTz(db, activeChild))
            val rows = loadAnswerEvents(db, activeChild)
            summarize(rows, weekStartMs(nowMs, tz), activeChild)
        } finally {
            try { db.close() } catch (_: Throwable) { }
        }
    }

    fun summarize(rows: List<AnswerEvent>, weekStartMs: Long, childId: String): JSONObject {
        var totalAnswered = 0
        var weekAnswered = 0
        var weekCorrect = 0
        for (row in rows) {
            val deltaAns: Int
            val deltaCor: Int
            when (row.type) {
                "answer", "flashcard" -> {
                    deltaAns = 1
                    deltaCor = if (row.correct) 1 else 0
                }
                "quiz" -> {
                    deltaAns = row.legacyTotal.coerceAtLeast(0)
                    deltaCor = row.legacyCorrect.coerceIn(0, deltaAns)
                }
                else -> {
                    deltaAns = 0
                    deltaCor = 0
                }
            }
            if (deltaAns <= 0) continue
            totalAnswered += deltaAns
            if (row.ts >= weekStartMs) {
                weekAnswered += deltaAns
                weekCorrect += deltaCor
            }
        }
        val weekAccuracy = if (weekAnswered > 0) (weekCorrect * 100 + weekAnswered / 2) / weekAnswered else -1
        return JSONObject()
            .put("ok", true)
            .put("childId", childId)
            .put("totalAnswered", totalAnswered)
            .put("weekAnswered", weekAnswered)
            .put("weekCorrect", weekCorrect)
            .put("weekAccuracy", if (weekAccuracy >= 0) weekAccuracy else JSONObject.NULL)
    }

    private fun weekStartMs(nowMs: Long, tz: TimeZone): Long = Calendar.getInstance(tz).apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, -6)
    }.timeInMillis

    private fun readKv(db: SQLiteDatabase, key: String): String = try {
        db.rawQuery("SELECT v FROM kv WHERE k=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    } catch (_: Throwable) { "" }

    private fun readChildTz(db: SQLiteDatabase, child: String): String {
        val raw = readKv(db, if (child.isEmpty()) "config" else "child:$child:config")
        if (raw.isBlank()) return ""
        return try { JSONObject(raw).optString("timezone") } catch (_: Exception) { "" }
    }

    private fun resolveTimeZone(rawZoneId: String): TimeZone {
        val id = rawZoneId.trim()
        if (id.isEmpty()) return TimeZone.getDefault()
        val tz = TimeZone.getTimeZone(id)
        return if (tz.id == "GMT" && id != "GMT" && id != "UTC") TimeZone.getDefault() else tz
    }

    private fun loadAnswerEvents(db: SQLiteDatabase, child: String): List<AnswerEvent> {
        val out = ArrayList<AnswerEvent>(128)
        try {
            db.rawQuery(
                "SELECT type, payload, ts FROM events WHERE child=? AND type IN ('answer','flashcard','quiz')",
                arrayOf(child)
            ).use { c ->
                while (c.moveToNext()) {
                    val type = c.getString(0).orEmpty()
                    val raw = c.getString(1).orEmpty()
                    val ts = c.getLong(2)
                    val p = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                    when (type) {
                        "answer", "flashcard" -> out.add(
                            AnswerEvent(type = type, ts = ts, correct = p.optBoolean("correct", false))
                        )
                        "quiz" -> if (!p.optBoolean("native", false)) {
                            out.add(
                                AnswerEvent(
                                    type = type,
                                    ts = ts,
                                    legacyTotal = p.optInt("total", 0),
                                    legacyCorrect = p.optInt("correct", 0)
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Throwable) { }
        return out
    }
}
