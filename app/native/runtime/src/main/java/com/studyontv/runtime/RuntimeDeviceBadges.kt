package com.studyontv.runtime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * 设备端学习徽章轻量聚合接口（托管于 `:runtime`，免重装主包即可给 TV/平板答题页右上角提供跨天累计数据）：
 * - 只读访问 WAL 模式 `studyontv.db`，严格按 `active_child` 隔离多孩子数据；
 * - 返回当前孩子的累计答题数与近 7 天答题/正确率，与页面已有的 `state.study` 合并计算 5 枚孩子学习徽章。
 */
object RuntimeDeviceBadges {
    const val ROUTE = "/api/runtime-ext/device/badges"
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
