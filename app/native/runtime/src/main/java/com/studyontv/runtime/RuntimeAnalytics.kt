package com.studyontv.runtime

import android.database.sqlite.SQLiteDatabase
import com.studyontv.host.HostBridge
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** 当前孩子生效出题范围匹配器：与宿主 `buildScopeFilter` / `effectiveBanks` 口径保持严格一致。 */
object RuntimeScopeMatcher {
    data class Spec(
        val subjects: Set<String> = emptySet(),
        val levels: Set<String> = emptySet(),
        val banks: Set<String> = emptySet(),
        val gradeSubjects: Map<String, List<String>> = emptyMap()
    ) {
        val isUnrestricted: Boolean
            get() = subjects.isEmpty() && levels.isEmpty() && banks.isEmpty() && gradeSubjects.isEmpty()

        fun matches(rawBank: String, rawSubject: String, rawLevel: String): Boolean {
            if (isUnrestricted) return true
            if (gradeSubjects.isNotEmpty()) {
                val allowed = gradeSubjects[rawLevel] ?: return false
                if (allowed.isNotEmpty() && rawSubject !in allowed) return false
            } else {
                if (subjects.isNotEmpty() && rawSubject !in subjects) return false
                if (levels.isNotEmpty() && rawLevel !in levels) return false
            }
            if (banks.isNotEmpty()) {
                val normBank = rawBank.trim().ifEmpty { "默认题库" }
                if (rawBank !in banks && normBank !in banks) return false
            }
            return true
        }
    }

    fun hasAnyScopeConfig(cfg: JSONObject): Boolean =
        stringList(cfg, "quizBanks").isNotEmpty() ||
            stringList(cfg, "quizSubjects").isNotEmpty() ||
            stringList(cfg, "quizLevels").isNotEmpty() ||
            parseGradeSubjects(cfg.optJSONObject("gradeSubjects")).isNotEmpty()

    fun fromConfig(cfg: JSONObject, existingBanks: Set<String>): Spec {
        val selectedBanks = stringList(cfg, "quizBanks")
        val effectiveBanks = if (selectedBanks.any { it in existingBanks }) selectedBanks.toSet() else emptySet()
        return Spec(
            subjects = stringList(cfg, "quizSubjects").toSet(),
            levels = stringList(cfg, "quizLevels").toSet(),
            banks = effectiveBanks,
            gradeSubjects = parseGradeSubjects(cfg.optJSONObject("gradeSubjects"))
        )
    }

    private fun stringList(obj: JSONObject, key: String): List<String> {
        val arr = obj.optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optString(i).trim()
            if (v.isNotEmpty()) out.add(v)
        }
        return out
    }

    private fun parseGradeSubjects(raw: JSONObject?): Map<String, List<String>> {
        if (raw == null) return emptyMap()
        val out = LinkedHashMap<String, List<String>>()
        val keys = raw.keys()
        var count = 0
        while (keys.hasNext() && count < 50) {
            val rawKey = keys.next()
            val grade = rawKey.trim()
            if (grade.isEmpty() || grade.length > 32) continue
            val arr = raw.optJSONArray(rawKey)
            val subs = ArrayList<String>()
            val seen = LinkedHashSet<String>()
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 50)) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty() && s.length <= 32 && seen.add(s)) subs.add(s)
                }
            }
            out[grade] = subs
            count++
        }
        return out
    }
}

/**
 * 热更内核侧学情范围隔离补丁：
 * 让已发布的 `v0.7.8+` 主包免重装即可按当前孩子的生效出题范围聚合「掌握进度」「分科目掌握度」「题库掌握率」，
 * 同时保留该孩子历史累计答题与正确率。新主包已原生带 `scopeFiltered=true` 时自动零开销放行。
 */
object RuntimeAnalytics {
    private const val DB_NAME = "studyontv.db"

    data class QuestionRow(
        val qid: String,
        val stem: String,
        val rawSubject: String,
        val level: String,
        val rawBank: String,
        val type: String,
        val tip: String,
        val enabled: Boolean,
        val presented: Int,
        val answered: Int,
        val correct: Int,
        val lastAt: Long,
        val lastCorrect: Int,
        val hasProgress: Boolean,
        val intervalDays: Long,
        val dueAt: Long
    )

    private class SubjectStat(val subject: String) {
        var total = 0; var answered = 0; var correct = 0; var wrong = 0; var mastered = 0
        val accuracy: Int get() = if (answered > 0) Math.round(correct * 100f / answered) else 0
    }

    private class BankStat(val bank: String) {
        var total = 0; var covered = 0; var answered = 0; var correct = 0; var wrong = 0
        val accuracy: Int get() = if (answered > 0) Math.round(correct * 100f / answered) else 0
    }

    fun intercept(request: RuntimeApiRequest, bridge: HostBridge?): RuntimeApiResponse? {
        if (request.method != "GET" || request.path != "/api/analytics") return null
        if ((!request.isParent && !request.integrationRead) || bridge == null) return null
        val cfg = try { JSONObject(bridge.configJson()) } catch (_: Exception) { return null }
        if (!RuntimeScopeMatcher.hasAnyScopeConfig(cfg)) return null
        val ctx = RuntimeOsController.currentKernel()?.appContext ?: return null
        val dbFile = ctx.getDatabasePath(DB_NAME)
        if (!dbFile.isFile) return null

        val fullPath = buildPathWithQuery(request.path, request.query)
        val raw = bridge.localApi("GET", fullPath, "", asParent = true, bypassIntercept = true)
        val env = try { JSONObject(raw) } catch (_: Exception) { return null }
        val status = env.optInt("status", 0)
        val body = env.optString("body")
        if (status !in 200..299) return RuntimeApiResponse(status.takeIf { it > 0 } ?: 500, body)
        val hostObj = try { JSONObject(body) } catch (_: Exception) { return RuntimeApiResponse(status, body) }
        if (hostObj.optBoolean("scopeFiltered", false)) return RuntimeApiResponse(status, body)

        val rows = try {
            loadRows(dbFile.path)
        } catch (_: Throwable) {
            return RuntimeApiResponse(status, body)
        }
        val childZone = resolveTimeZone(cfg.optString("timezone"))
        val nowMs = System.currentTimeMillis()
        val todayStart = resolveTodayStart(hostObj.optJSONArray("daily"), childZone, nowMs)
        val forecastBounds = buildForecastBounds(todayStart, childZone)
        val scoped = aggregateQuestions(rows, cfg, nowMs, forecastBounds) ?: return RuntimeApiResponse(status, body)

        val overview = hostObj.optJSONObject("overview") ?: JSONObject().also { hostObj.put("overview", it) }
        val patch = scoped.getJSONObject("overviewPatch")
        val keys = patch.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            overview.put(k, patch.get(k))
        }
        hostObj.put("maturity", scoped.getJSONObject("maturity"))
            .put("bySubject", scoped.getJSONArray("bySubject"))
            .put("byBank", scoped.getJSONArray("byBank"))
            .put("hardQuestions", scoped.getJSONArray("hardQuestions"))
            .put("forecast", scoped.getJSONArray("forecast"))
            .put("scopeFiltered", true)
        return RuntimeApiResponse(200, hostObj.toString())
    }

    fun aggregateQuestions(
        rows: List<QuestionRow>,
        cfg: JSONObject,
        nowMs: Long,
        forecastBounds: Array<Triple<Long, Long, String>>
    ): JSONObject? {
        val existingBanks = HashSet<String>(rows.size.coerceAtLeast(8))
        for (row in rows) {
            existingBanks.add(row.rawBank.trim().ifEmpty { "默认题库" })
        }
        val spec = RuntimeScopeMatcher.fromConfig(cfg, existingBanks)
        if (spec.isUnrestricted) return null

        val wrongOnly = cfg.optString("spacedScope") == "wrong_only"
        val subjects = LinkedHashMap<String, SubjectStat>()
        val banks = LinkedHashMap<String, BankStat>()
        val hardCandidates = ArrayList<Pair<Long, JSONObject>>()
        val forecastCounts = IntArray(forecastBounds.size)
        var totalQuestions = 0; var unseen = 0; var learning = 0; var young = 0; var mature = 0
        var studiedQuestions = 0; var wrongCount = 0; var dueNow = 0
        var totalAnswered = 0; var totalCorrect = 0

        for (r in rows) {
            totalAnswered += r.answered
            totalCorrect += r.correct
            if (!spec.matches(r.rawBank, r.rawSubject, r.level)) continue

            val subjectKey = r.rawSubject.trim().ifEmpty { "未分类" }
            val bankKey = r.rawBank.trim().ifEmpty { "默认题库" }
            if (r.enabled || r.answered > 0) {
                subjects.getOrPut(subjectKey) { SubjectStat(subjectKey) }.apply {
                    answered += r.answered
                    correct += r.correct
                }
                banks.getOrPut(bankKey) { BankStat(bankKey) }.apply {
                    answered += r.answered
                    correct += r.correct
                }
            }
            if (!r.enabled) continue

            totalQuestions++
            if (r.lastCorrect == 0) wrongCount++
            val isMastered = r.hasProgress && r.intervalDays >= 21L
            if (!r.hasProgress && r.answered == 0) {
                unseen++
            } else if (!r.hasProgress) {
                learning++
            } else {
                when {
                    r.intervalDays <= 1L -> learning++
                    r.intervalDays <= 20L -> young++
                    else -> mature++
                }
                if (!wrongOnly || r.lastCorrect == 0 || r.answered > r.correct) {
                    if (r.dueAt <= nowMs) dueNow++
                    for (d in forecastBounds.indices) {
                        val (fStart, fEnd, _) = forecastBounds[d]
                        val hit = if (d == 0) r.dueAt < fEnd else r.dueAt in fStart until fEnd
                        if (hit) { forecastCounts[d]++; break }
                    }
                }
            }
            if (r.hasProgress || r.answered > 0) studiedQuestions++

            subjects.getOrPut(subjectKey) { SubjectStat(subjectKey) }.apply {
                total++
                if (r.lastCorrect == 0) wrong++
                if (isMastered) mastered++
            }
            banks.getOrPut(bankKey) { BankStat(bankKey) }.apply {
                total++
                if (r.correct > 0) covered++
                if (r.lastCorrect == 0) wrong++
            }

            val wrongTimes = r.answered - r.correct
            if (wrongTimes > 0) {
                val sortScore = wrongTimes.toLong() * 1_000_000_000_000L + (r.lastAt.coerceAtLeast(0L) / 1000L)
                hardCandidates.add(
                    sortScore to JSONObject()
                        .put("id", r.qid).put("q", r.stem).put("subject", r.rawSubject.trim()).put("level", r.level)
                        .put("bank", bankKey).put("type", r.type.ifBlank { "single" }).put("presented", r.presented)
                        .put("answered", r.answered).put("correct", r.correct).put("wrongTimes", wrongTimes)
                        .put("lastCorrect", if (r.lastCorrect < 0) JSONObject.NULL else (r.lastCorrect == 1))
                        .put("tip", r.tip)
                )
            }
        }

        val bySubjectArr = JSONArray()
        subjects.values.filter { it.total > 0 }.sortedWith(
            compareByDescending<SubjectStat> { it.wrong }
                .thenBy { if (it.answered > 0) it.accuracy else 101 }
                .thenByDescending { it.total }
        ).forEach { s ->
            bySubjectArr.put(
                JSONObject()
                    .put("subject", s.subject).put("total", s.total)
                    .put("answered", s.answered).put("correct", s.correct)
                    .put("wrong", s.wrong).put("accuracy", s.accuracy).put("mastered", s.mastered)
            )
        }

        val byBankArr = JSONArray()
        banks.values.filter { it.total > 0 }.sortedByDescending { it.total }.forEach { b ->
            byBankArr.put(
                JSONObject()
                    .put("bank", b.bank).put("total", b.total)
                    .put("covered", b.covered).put("wrong", b.wrong).put("accuracy", b.accuracy)
            )
        }

        hardCandidates.sortByDescending { it.first }
        val hardArr = JSONArray()
        for (i in 0 until minOf(20, hardCandidates.size)) hardArr.put(hardCandidates[i].second)

        val forecastArr = JSONArray()
        for (d in forecastBounds.indices) {
            forecastArr.put(
                JSONObject()
                    .put("dayOffset", d)
                    .put("label", forecastBounds[d].third)
                    .put("dueCount", forecastCounts[d])
            )
        }

        val accuracyPercent = if (totalAnswered > 0) Math.round(totalCorrect * 100f / totalAnswered) else 0
        val overviewPatch = JSONObject()
            .put("totalQuestions", totalQuestions)
            .put("studiedQuestions", studiedQuestions)
            .put("masteredQuestions", mature)
            .put("learningQuestions", (studiedQuestions - mature).coerceAtLeast(0))
            .put("wrongCount", wrongCount)
            .put("dueNow", dueNow)
            .put("totalAnswered", totalAnswered)
            .put("totalCorrect", totalCorrect)
            .put("accuracyPercent", accuracyPercent)

        val maturity = JSONObject()
            .put("unseen", unseen)
            .put("learning", learning)
            .put("young", young)
            .put("mature", mature)

        return JSONObject()
            .put("overviewPatch", overviewPatch)
            .put("maturity", maturity)
            .put("bySubject", bySubjectArr)
            .put("byBank", byBankArr)
            .put("hardQuestions", hardArr)
            .put("forecast", forecastArr)
    }

    private fun loadRows(dbPath: String): List<QuestionRow> {
        val db = SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            val rawChild = db.rawQuery("SELECT v FROM kv WHERE k=?", arrayOf("active_child")).use {
                if (it.moveToFirst()) it.getString(0).orEmpty() else ""
            }
            val child = if (rawChild.isEmpty()) "" else {
                val exists = db.rawQuery("SELECT 1 FROM children WHERE id=? LIMIT 1", arrayOf(rawChild)).use { it.moveToFirst() }
                if (exists) rawChild else ""
            }
            val out = ArrayList<QuestionRow>(256)
            db.rawQuery(
                "SELECT questions.id,questions.stem,questions.subject,questions.level,questions.bank,questions.type,questions.tip," +
                    "COALESCE(stats.presented,0),COALESCE(stats.answered,0),COALESCE(stats.correct,0)," +
                    "COALESCE(stats.last_at,0),COALESCE(stats.last_correct,-1)," +
                    "progress.qid IS NOT NULL,COALESCE(progress.interval_days,0),COALESCE(progress.due_at,0),questions.enabled " +
                    "FROM questions " +
                    "LEFT JOIN question_stats stats ON questions.id=stats.qid AND stats.child=? " +
                    "LEFT JOIN question_progress progress ON questions.id=progress.qid AND progress.child=?",
                arrayOf(child, child)
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        QuestionRow(
                            qid = c.getString(0) ?: "",
                            stem = c.getString(1) ?: "",
                            rawSubject = c.getString(2) ?: "",
                            level = c.getString(3) ?: "",
                            rawBank = c.getString(4) ?: "",
                            type = c.getString(5) ?: "",
                            tip = c.getString(6) ?: "",
                            enabled = c.getInt(15) != 0,
                            presented = c.getInt(7),
                            answered = c.getInt(8),
                            correct = c.getInt(9),
                            lastAt = c.getLong(10),
                            lastCorrect = c.getInt(11),
                            hasProgress = c.getInt(12) != 0,
                            intervalDays = c.getLong(13),
                            dueAt = c.getLong(14)
                        )
                    )
                }
            }
            out
        } finally {
            try { db.close() } catch (_: Throwable) { }
        }
    }

    private fun resolveTimeZone(rawZoneId: String): TimeZone {
        val id = rawZoneId.trim()
        if (id.isEmpty()) return TimeZone.getDefault()
        val tz = TimeZone.getTimeZone(id)
        return if (tz.id == "GMT" && id != "GMT" && id != "UTC") TimeZone.getDefault() else tz
    }

    private fun resolveTodayStart(daily: JSONArray?, zone: TimeZone, fallbackNowMs: Long): Long {
        val lastDate = daily?.takeIf { it.length() > 0 }?.optJSONObject(daily.length() - 1)?.optString("date").orEmpty().trim()
        if (lastDate.length == 10) {
            try {
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone; isLenient = false }
                val parsed = fmt.parse(lastDate)
                if (parsed != null) return parsed.time
            } catch (_: Exception) { }
        }
        return Calendar.getInstance(zone).apply {
            timeInMillis = fallbackNowMs
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun buildForecastBounds(todayStart: Long, zone: TimeZone): Array<Triple<Long, Long, String>> = Array(7) { offset ->
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = todayStart
            add(Calendar.DAY_OF_YEAR, offset)
        }
        val start = cal.timeInMillis
        val label = when (offset) {
            0 -> "今天"
            1 -> "明天"
            else -> "${cal.get(Calendar.MONTH) + 1}/${cal.get(Calendar.DAY_OF_MONTH)}"
        }
        cal.add(Calendar.DAY_OF_YEAR, 1)
        Triple(start, cal.timeInMillis, label)
    }

    private fun buildPathWithQuery(path: String, query: Map<String, String>): String {
        if (query.isEmpty()) return path
        val qs = query.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$path?$qs"
    }
}
