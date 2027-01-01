package com.studyontv.runtime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 年度学习总结汇总器（托管于 `:runtime`，免重装主包即可支持按自然年精确聚合）：
 * - 以只读模式访问宿主 SQLite WAL 库 `studyontv.db`，严格按 `active_child` 隔离多孩子数据；
 * - 聚合年度总答题、正确率、打卡天数、最长连胜、12 个月节奏、学科排行、最高产日、最常时段与攻克错题数。
 */
object RuntimeYearSummary {
    const val ROUTE = "/api/runtime-ext/year-summary"
    private const val DB_NAME = "studyontv.db"

    data class EventRow(
        val type: String,
        val ts: Long,
        val qid: String = "",
        val correct: Boolean = false,
        val legacyTotal: Int = 0,
        val legacyCorrect: Int = 0,
        val rewardMinutes: Double = 0.0,
        val usageMs: Long = 0L
    )

    fun handleApi(request: RuntimeApiRequest, kernel: OsKernel?): RuntimeApiResponse? {
        if (!request.isParent || request.method != "GET" || request.path != ROUTE) return null
        val ctx = kernel?.appContext ?: return RuntimeApiResponse(503, """{"ok":false,"error":"kernel_not_attached"}""")
        val requestedYear = request.query["year"]?.trim()?.toIntOrNull()?.takeIf { it in 2020..2100 }
        return try {
            val payload = queryFromDatabase(ctx, requestedYear, System.currentTimeMillis())
            RuntimeApiResponse(200, payload.toString())
        } catch (t: Throwable) {
            kernel.log("warn", "YearSummary", "failed: ${t.javaClass.simpleName}: ${t.message ?: ""}")
            RuntimeApiResponse(500, JSONObject().put("ok", false).put("error", "year_summary_failed").toString())
        }
    }

    private fun queryFromDatabase(ctx: Context, requestedYear: Int?, nowMs: Long): JSONObject {
        val dbFile = ctx.getDatabasePath(DB_NAME)
        if (!dbFile.isFile) {
            val currentYear = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.YEAR)
            return aggregate(
                rows = emptyList(),
                subjectByQid = emptyMap(),
                childId = "",
                childName = "",
                masteredCount = 0,
                timeZone = TimeZone.getDefault(),
                nowMs = nowMs,
                requestedYear = requestedYear ?: currentYear
            )
        }
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            val activeChild = readKv(db, "active_child")
            val childName = resolveChildName(db, activeChild)
            val tz = resolveTimeZone(readChildConfigTz(db, activeChild))
            val subjectByQid = loadSubjectMap(db)
            val masteredCount = countMastered(db, activeChild)
            val rows = loadEventRows(db, activeChild)
            aggregate(
                rows = rows,
                subjectByQid = subjectByQid,
                childId = activeChild,
                childName = childName,
                masteredCount = masteredCount,
                timeZone = tz,
                nowMs = nowMs,
                requestedYear = requestedYear
            )
        } finally {
            try { db.close() } catch (_: Throwable) { }
        }
    }

    fun aggregate(
        rows: List<EventRow>,
        subjectByQid: Map<String, String>,
        childId: String,
        childName: String,
        masteredCount: Int,
        timeZone: TimeZone,
        nowMs: Long,
        requestedYear: Int? = null
    ): JSONObject {
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val currentYear = nowCal.get(Calendar.YEAR)
        val currentMonth = nowCal.get(Calendar.MONTH)

        val cal = Calendar.getInstance(timeZone)
        val answeredByYear = HashMap<Int, Int>()
        val yearsSeen = HashSet<Int>()
        for (row in rows) {
            if (row.ts <= 0L) continue
            cal.timeInMillis = row.ts
            val y = cal.get(Calendar.YEAR)
            if (y !in 2020..2100) continue
            yearsSeen.add(y)
            val delta = when (row.type) {
                "answer", "flashcard" -> 1
                "quiz" -> row.legacyTotal.coerceAtLeast(0)
                else -> 0
            }
            if (delta > 0) answeredByYear[y] = (answeredByYear[y] ?: 0) + delta
        }
        val validCurrentYear = currentYear in 2020..2100
        if (validCurrentYear) yearsSeen.add(currentYear)
        val availableYears = yearsSeen.sortedDescending()

        val targetYear = requestedYear ?: if (!validCurrentYear && availableYears.isNotEmpty()) {
            availableYears.first()
        } else {
            val prevYear = currentYear - 1
            val prevAnswered = answeredByYear[prevYear] ?: 0
            val curAnswered = answeredByYear[currentYear] ?: 0
            // 1 月份刚跨年且今年题量还很少时，默认展示刚结束的上一年年度总结
            if (currentMonth == Calendar.JANUARY && prevAnswered > 0 && curAnswered < 10) prevYear else currentYear
        }

        val monthAnswered = IntArray(12)
        val monthCorrect = IntArray(12)
        val monthDaySets = Array(12) { HashSet<Int>() }
        val hourAnswered = IntArray(24)
        val activeDayOrdinals = HashSet<Int>()
        val dayAnswered = HashMap<Int, Int>()
        val dayCorrect = HashMap<Int, Int>()
        val dayLabelMap = HashMap<Int, String>()
        val subjectAnswered = HashMap<String, Int>()
        val subjectCorrect = HashMap<String, Int>()
        val qidHadWrong = HashSet<String>()
        val qidLastCorrect = HashMap<String, Boolean>()

        var totalAnswered = 0
        var totalCorrect = 0
        var roundsCompleted = 0
        var earnedMinutes = 0.0
        var watchMs = 0L
        var firstActiveTs = Long.MAX_VALUE
        var firstActiveDay = ""

        val sortedRows = rows.asSequence()
            .filter { it.ts > 0L }
            .sortedBy { it.ts }
            .toList()

        for (row in sortedRows) {
            cal.timeInMillis = row.ts
            if (cal.get(Calendar.YEAR) != targetYear) continue
            val month = cal.get(Calendar.MONTH)
            val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
            val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
            val hour = cal.get(Calendar.HOUR_OF_DAY)

            when (row.type) {
                "usage" -> watchMs += row.usageMs.coerceAtLeast(0L)
                "quiz_pass" -> {
                    roundsCompleted++
                    if (row.rewardMinutes > 0.0) earnedMinutes += row.rewardMinutes
                }
                "answer", "flashcard" -> {
                    totalAnswered++
                    if (row.correct) totalCorrect++
                    monthAnswered[month]++
                    if (row.correct) monthCorrect[month]++
                    monthDaySets[month].add(dayOfMonth)
                    hourAnswered[hour]++
                    activeDayOrdinals.add(dayOfYear)
                    dayAnswered[dayOfYear] = (dayAnswered[dayOfYear] ?: 0) + 1
                    if (row.correct) dayCorrect[dayOfYear] = (dayCorrect[dayOfYear] ?: 0) + 1
                    val dateStr = formatDate(targetYear, month + 1, dayOfMonth)
                    dayLabelMap[dayOfYear] = dateStr
                    if (row.ts < firstActiveTs) {
                        firstActiveTs = row.ts
                        firstActiveDay = dateStr
                    }
                    if (row.qid.isNotEmpty()) {
                        val subj = subjectByQid[row.qid].orEmpty().trim()
                        if (subj.isNotEmpty()) {
                            subjectAnswered[subj] = (subjectAnswered[subj] ?: 0) + 1
                            if (row.correct) subjectCorrect[subj] = (subjectCorrect[subj] ?: 0) + 1
                        }
                        if (!row.correct) qidHadWrong.add(row.qid)
                        qidLastCorrect[row.qid] = row.correct
                    }
                }
                "quiz" -> {
                    val t = row.legacyTotal.coerceAtLeast(0)
                    val c = row.legacyCorrect.coerceIn(0, t)
                    if (t > 0) {
                        totalAnswered += t
                        totalCorrect += c
                        monthAnswered[month] += t
                        monthCorrect[month] += c
                        monthDaySets[month].add(dayOfMonth)
                        hourAnswered[hour] += t
                        activeDayOrdinals.add(dayOfYear)
                        dayAnswered[dayOfYear] = (dayAnswered[dayOfYear] ?: 0) + t
                        dayCorrect[dayOfYear] = (dayCorrect[dayOfYear] ?: 0) + c
                        val dateStr = formatDate(targetYear, month + 1, dayOfMonth)
                        dayLabelMap[dayOfYear] = dateStr
                        if (row.ts < firstActiveTs) {
                            firstActiveTs = row.ts
                            firstActiveDay = dateStr
                        }
                    }
                }
            }
        }

        val accuracy = if (totalAnswered > 0) (totalCorrect * 100 + totalAnswered / 2) / totalAnswered else 0
        val longestStreak = computeLongestStreak(activeDayOrdinals)
        val conqueredWrongCount = qidHadWrong.count { qidLastCorrect[it] == true }

        val peakEntry = dayAnswered.entries.maxWithOrNull(
            compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }
        )
        val peakDay = peakEntry?.let { entry ->
            JSONObject()
                .put("date", dayLabelMap[entry.key].orEmpty())
                .put("answered", entry.value)
                .put("correct", dayCorrect[entry.key] ?: 0)
        }

        var peakHour = -1
        var peakHourCount = 0
        for (h in 0 until 24) {
            if (hourAnswered[h] > peakHourCount) {
                peakHourCount = hourAnswered[h]
                peakHour = h
            }
        }
        val timeSlot = resolveTimeSlot(peakHour)

        val monthlyArr = JSONArray()
        for (m in 0 until 12) {
            monthlyArr.put(
                JSONObject()
                    .put("month", m + 1)
                    .put("answered", monthAnswered[m])
                    .put("correct", monthCorrect[m])
                    .put("activeDays", monthDaySets[m].size)
            )
        }

        val subjectsArr = JSONArray()
        subjectAnswered.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(6)
            .forEach { (subj, ans) ->
                val cor = subjectCorrect[subj] ?: 0
                val acc = if (ans > 0) (cor * 100 + ans / 2) / ans else 0
                subjectsArr.put(
                    JSONObject()
                        .put("subject", subj)
                        .put("answered", ans)
                        .put("correct", cor)
                        .put("accuracy", acc)
                )
            }

        val titleId = pickAnnualTitle(
            totalAnswered = totalAnswered,
            accuracy = accuracy,
            activeDays = activeDayOrdinals.size,
            longestStreak = longestStreak,
            conqueredWrongCount = conqueredWrongCount
        )

        return JSONObject()
            .put("ok", true)
            .put("year", targetYear)
            .put("availableYears", JSONArray(availableYears))
            .put("childId", childId)
            .put("childName", childName)
            .put("activeDays", activeDayOrdinals.size)
            .put("firstActiveDay", firstActiveDay)
            .put("totalAnswered", totalAnswered)
            .put("totalCorrect", totalCorrect)
            .put("accuracy", accuracy)
            .put("roundsCompleted", roundsCompleted)
            .put("longestStreak", longestStreak)
            .put("masteredCount", masteredCount)
            .put("conqueredWrongCount", conqueredWrongCount)
            .put("earnedMinutes", Math.round(earnedMinutes))
            .put("watchMinutes", watchMs / 60_000L)
            .put("peakDay", peakDay ?: JSONObject.NULL)
            .put("peakHour", peakHour)
            .put("timeSlot", timeSlot)
            .put("titleId", titleId)
            .put("monthly", monthlyArr)
            .put("subjects", subjectsArr)
    }

    fun computeLongestStreak(dayOrdinals: Collection<Int>): Int {
        if (dayOrdinals.isEmpty()) return 0
        val sorted = dayOrdinals.distinct().sorted()
        var best = 1
        var cur = 1
        for (i in 1 until sorted.size) {
            if (sorted[i] == sorted[i - 1] + 1) {
                cur++
                if (cur > best) best = cur
            } else {
                cur = 1
            }
        }
        return best
    }

    fun pickAnnualTitle(
        totalAnswered: Int,
        accuracy: Int,
        activeDays: Int,
        longestStreak: Int,
        conqueredWrongCount: Int
    ): String = when {
        longestStreak >= 14 || activeDays >= 60 -> "streak_master"
        totalAnswered >= 50 && accuracy >= 90 -> "precision_star"
        conqueredWrongCount >= 15 -> "wrong_conqueror"
        totalAnswered >= 300 -> "quiz_marathon"
        totalAnswered >= 20 -> "rising_scholar"
        else -> "fresh_start"
    }

    private fun resolveTimeSlot(hour: Int): String = when (hour) {
        in 6..11 -> "morning"
        in 12..17 -> "afternoon"
        in 18..21 -> "evening"
        in 0..5, in 22..23 -> "night"
        else -> ""
    }

    private fun formatDate(year: Int, month: Int, day: Int): String =
        String.format(Locale.US, "%04d-%02d-%02d", year, month, day)

    private fun readKv(db: SQLiteDatabase, key: String): String = try {
        db.rawQuery("SELECT v FROM kv WHERE k=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    } catch (_: Throwable) { "" }

    private fun readChildConfigTz(db: SQLiteDatabase, child: String): String {
        val key = if (child.isEmpty()) "config" else "child:$child:config"
        val raw = readKv(db, key)
        if (raw.isBlank()) return ""
        return try { JSONObject(raw).optString("timezone") } catch (_: Exception) { "" }
    }

    private fun resolveTimeZone(rawZoneId: String): TimeZone {
        val id = rawZoneId.trim()
        if (id.isEmpty()) return TimeZone.getDefault()
        val tz = TimeZone.getTimeZone(id)
        return if (tz.id == "GMT" && id != "GMT" && id != "UTC") TimeZone.getDefault() else tz
    }

    private fun resolveChildName(db: SQLiteDatabase, childId: String): String = try {
        db.rawQuery("SELECT name FROM children WHERE id=?", arrayOf(childId)).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }
    } catch (_: Throwable) { "" }

    private fun loadSubjectMap(db: SQLiteDatabase): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            db.rawQuery("SELECT id, subject FROM questions", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0).orEmpty()
                    val subj = c.getString(1).orEmpty().trim()
                    if (id.isNotEmpty() && subj.isNotEmpty()) out[id] = subj
                }
            }
        } catch (_: Throwable) { }
        return out
    }

    private fun countMastered(db: SQLiteDatabase, child: String): Int = try {
        db.rawQuery(
            "SELECT COUNT(*) FROM question_stats WHERE child=? AND answered>0 AND last_correct=1",
            arrayOf(child)
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    } catch (_: Throwable) { 0 }

    private fun loadEventRows(db: SQLiteDatabase, child: String): List<EventRow> {
        val out = ArrayList<EventRow>(256)
        try {
            db.rawQuery(
                "SELECT type, payload, ts FROM events WHERE child=? AND type IN ('answer','flashcard','quiz','quiz_pass','usage') ORDER BY ts ASC",
                arrayOf(child)
            ).use { c ->
                while (c.moveToNext()) {
                    val type = c.getString(0).orEmpty()
                    val raw = c.getString(1).orEmpty()
                    val ts = c.getLong(2)
                    val p = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
                    when (type) {
                        "usage" -> out.add(EventRow(type = type, ts = ts, usageMs = p.optLong("milliseconds", 0L)))
                        "quiz_pass" -> out.add(EventRow(type = type, ts = ts, rewardMinutes = p.optDouble("minutes", 0.0)))
                        "answer", "flashcard" -> out.add(
                            EventRow(
                                type = type,
                                ts = ts,
                                qid = p.optString("qid"),
                                correct = p.optBoolean("correct", false)
                            )
                        )
                        "quiz" -> if (!p.optBoolean("native", false)) {
                            out.add(
                                EventRow(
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
