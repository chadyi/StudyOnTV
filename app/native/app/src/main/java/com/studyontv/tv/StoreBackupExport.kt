package com.studyontv.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

private const val STREAM_QUESTION_BATCH = 100

/** 流式写入整机备份到文件：逐批拉取题目与内联媒体并即时写出，避免大题库一次性 JSONObject.toString() 引发电视端 OOM。 */
internal fun LocalStore.exportBackupToFileImpl(includeQuestions: Boolean, targetFile: File) {
    ensureDefaultChild()
    val kvObj = JSONObject()
    readableDatabase.rawQuery("SELECT k,v FROM kv", null).use { c ->
        while (c.moveToNext()) {
            val k = c.getString(0) ?: continue
            if (k in LocalStore.SECRET_KV_KEYS || k.startsWith("rt_secret_") || k.contains(":rt_secret_") || LocalStore.isEphemeralKvKey(k)) continue
            kvObj.put(k, inlineKvMediaForBackup(mediaDir, k, c.getString(1) ?: ""))
        }
    }
    val bankAuto = BankAutomation.settings(this).apply { remove("running") }
    BufferedWriter(OutputStreamWriter(FileOutputStream(targetFile), Charsets.UTF_8), 32 * 1024).use { w ->
        fun writeField(name: String, rawJson: String, first: Boolean = false) {
            if (!first) w.write(",")
            w.write(JSONObject.quote(name))
            w.write(":")
            w.write(rawJson)
        }
        w.write("{")
        writeField("format", JSONObject.quote("studyontv-backup"), first = true)
        writeField("version", "1")
        writeField("exportedAt", System.currentTimeMillis().toString())
        writeField("appVersion", JSONObject.quote(BuildConfig.VERSION_NAME))
        writeField("deviceName", JSONObject.quote(Prefs.deviceName(appContext)))
        writeField("includeQuestions", if (includeQuestions) "true" else "false")
        writeField("activeChild", JSONObject.quote(activeChild()))
        writeField("children", children().toString())
        writeField("kv", kvObj.toString())

        w.write(",\"questions\":[")
        if (includeQuestions) {
            var offset = 0
            var firstQ = true
            while (true) {
                val batch = readQuestions(
                    "SELECT questions.*,0 AS presented,0 AS answered_count,0 AS correct_count,-1 AS last_correct FROM questions ORDER BY rowid ASC LIMIT $STREAM_QUESTION_BATCH OFFSET $offset",
                    emptyArray()
                )
                if (batch.length() == 0) break
                for (i in 0 until batch.length()) {
                    val q = MediaStore.inlineQuestionMedia(mediaDir, batch.getJSONObject(i))
                    q.remove("stats")
                    if (!firstQ) w.write(",")
                    firstQ = false
                    w.write(q.toString())
                }
                offset += batch.length()
                if (batch.length() < STREAM_QUESTION_BATCH) break
            }
        }
        w.write("]")

        w.write(",\"questionStats\":[")
        var firstStat = true
        readableDatabase.rawQuery("SELECT qid,child,presented,answered,correct,last_at,last_correct,COALESCE(last_wrong_answer,'') FROM question_stats", null).use { c ->
            while (c.moveToNext()) {
                val lw = c.getString(7) ?: ""
                val item = JSONObject()
                    .put("qid", c.getString(0)).put("child", c.getString(1) ?: "")
                    .put("presented", c.getInt(2)).put("answered", c.getInt(3))
                    .put("correct", c.getInt(4)).put("lastAt", c.getLong(5))
                    .put("lastCorrect", c.getInt(6))
                    .apply { if (lw.isNotEmpty()) put("lastWrongAnswer", lw) }
                if (!firstStat) w.write(",")
                firstStat = false
                w.write(item.toString())
            }
        }
        w.write("]")

        w.write(",\"questionProgress\":[")
        var firstProg = true
        readableDatabase.rawQuery("SELECT qid,child,repetitions,interval_days,ease,due_at,updated_at FROM question_progress", null).use { c ->
            while (c.moveToNext()) {
                val item = JSONObject()
                    .put("qid", c.getString(0)).put("child", c.getString(1) ?: "")
                    .put("repetitions", c.getInt(2)).put("intervalDays", c.getLong(3))
                    .put("ease", c.getDouble(4)).put("dueAt", c.getLong(5))
                    .put("updatedAt", c.getLong(6))
                if (!firstProg) w.write(",")
                firstProg = false
                w.write(item.toString())
            }
        }
        w.write("]")

        w.write(",\"events\":[")
        var firstEvent = true
        readableDatabase.rawQuery("SELECT type,payload,ts,child FROM events ORDER BY id DESC LIMIT 5000", null).use { c ->
            while (c.moveToNext()) {
                val rawPayload = c.getString(1) ?: "{}"
                val parsedPayload: Any = try { JSONObject(rawPayload) } catch (_: Exception) { rawPayload }
                val item = JSONObject()
                    .put("type", c.getString(0) ?: "")
                    .put("payload", parsedPayload)
                    .put("ts", c.getLong(2))
                    .put("child", c.getString(3) ?: "")
                if (!firstEvent) w.write(",")
                firstEvent = false
                w.write(item.toString())
            }
        }
        w.write("]")

        w.write(",\"reviews\":[")
        var firstReview = true
        readableDatabase.rawQuery("SELECT payload FROM reviews ORDER BY ts DESC LIMIT 200", null).use { c ->
            while (c.moveToNext()) {
                val r = try { JSONObject(c.getString(0) ?: "{}") } catch (_: Exception) { continue }
                r.optJSONObject("input")?.let { input ->
                    val d = input.optString("drawing")
                    if (d.isNotEmpty()) {
                        val inlined = MediaStore.toDataUrl(mediaDir, d)
                        if (inlined.isEmpty()) input.remove("drawing") else input.put("drawing", inlined)
                    }
                }
                r.optJSONObject("question")?.let { q ->
                    r.put("question", MediaStore.inlineQuestionMedia(mediaDir, q))
                }
                if (!firstReview) w.write(",")
                firstReview = false
                w.write(r.toString())
            }
        }
        w.write("]")

        writeField("rtDocs", exportRuntimeDocsImpl().toString())
        writeField("speech", SpeechReader.settings(this).toString())
        writeField("grading", GradingService.settings(this, includeKey = false).toString())
        writeField("bankAutomation", bankAuto.toString())
        w.write("}")
        w.flush()
    }
}

/** 整机备份导出：含多孩子、规则、题库内联媒体与学习记录，自动脱敏密钥。 */
internal fun LocalStore.exportBackupImpl(includeQuestions: Boolean): JSONObject {
    ensureDefaultChild()
    val kvObj = JSONObject()
    readableDatabase.rawQuery("SELECT k,v FROM kv", null).use { c ->
        while (c.moveToNext()) {
            val k = c.getString(0) ?: continue
            if (k in LocalStore.SECRET_KV_KEYS || k.startsWith("rt_secret_") || k.contains(":rt_secret_") || LocalStore.isEphemeralKvKey(k)) continue
            kvObj.put(k, inlineKvMediaForBackup(mediaDir, k, c.getString(1) ?: ""))
        }
    }
    val exportedQuestions = JSONArray()
    if (includeQuestions) {
        val all = readQuestions(
            "SELECT questions.*,0 AS presented,0 AS answered_count,0 AS correct_count,-1 AS last_correct FROM questions ORDER BY rowid ASC",
            emptyArray()
        )
        for (i in 0 until all.length()) {
            val q = MediaStore.inlineQuestionMedia(mediaDir, all.getJSONObject(i))
            q.remove("stats")
            exportedQuestions.put(q)
        }
    }
    val statsArr = JSONArray()
    readableDatabase.rawQuery("SELECT qid,child,presented,answered,correct,last_at,last_correct,COALESCE(last_wrong_answer,'') FROM question_stats", null).use { c ->
        while (c.moveToNext()) {
            val lw = c.getString(7) ?: ""
            statsArr.put(
                JSONObject()
                    .put("qid", c.getString(0)).put("child", c.getString(1) ?: "")
                    .put("presented", c.getInt(2)).put("answered", c.getInt(3))
                    .put("correct", c.getInt(4)).put("lastAt", c.getLong(5))
                    .put("lastCorrect", c.getInt(6))
                    .apply { if (lw.isNotEmpty()) put("lastWrongAnswer", lw) }
            )
        }
    }
    val progressArr = JSONArray()
    readableDatabase.rawQuery("SELECT qid,child,repetitions,interval_days,ease,due_at,updated_at FROM question_progress", null).use { c ->
        while (c.moveToNext()) {
            progressArr.put(
                JSONObject()
                    .put("qid", c.getString(0)).put("child", c.getString(1) ?: "")
                    .put("repetitions", c.getInt(2)).put("intervalDays", c.getLong(3))
                    .put("ease", c.getDouble(4)).put("dueAt", c.getLong(5))
                    .put("updatedAt", c.getLong(6))
            )
        }
    }
    val eventsArr = JSONArray()
    readableDatabase.rawQuery("SELECT type,payload,ts,child FROM events ORDER BY id DESC LIMIT 5000", null).use { c ->
        while (c.moveToNext()) {
            val rawPayload = c.getString(1) ?: "{}"
            val parsedPayload: Any = try { JSONObject(rawPayload) } catch (_: Exception) { rawPayload }
            eventsArr.put(
                JSONObject()
                    .put("type", c.getString(0) ?: "")
                    .put("payload", parsedPayload)
                    .put("ts", c.getLong(2))
                    .put("child", c.getString(3) ?: "")
            )
        }
    }
    val reviewsArr = JSONArray()
    readableDatabase.rawQuery("SELECT payload FROM reviews ORDER BY ts DESC LIMIT 200", null).use { c ->
        while (c.moveToNext()) {
            val r = try { JSONObject(c.getString(0) ?: "{}") } catch (_: Exception) { continue }
            r.optJSONObject("input")?.let { input ->
                val d = input.optString("drawing")
                if (d.isNotEmpty()) {
                    val inlined = MediaStore.toDataUrl(mediaDir, d)
                    if (inlined.isEmpty()) input.remove("drawing") else input.put("drawing", inlined)
                }
            }
            r.optJSONObject("question")?.let { q ->
                r.put("question", MediaStore.inlineQuestionMedia(mediaDir, q))
            }
            reviewsArr.put(r)
        }
    }
    val bankAuto = BankAutomation.settings(this).apply { remove("running") }
    return JSONObject()
        .put("format", "studyontv-backup")
        .put("version", 1)
        .put("exportedAt", System.currentTimeMillis())
        .put("appVersion", BuildConfig.VERSION_NAME)
        .put("deviceName", Prefs.deviceName(appContext))
        .put("includeQuestions", includeQuestions)
        .put("activeChild", activeChild())
        .put("children", children())
        .put("kv", kvObj)
        .put("questions", exportedQuestions)
        .put("questionStats", statsArr)
        .put("questionProgress", progressArr)
        .put("events", eventsArr)
        .put("reviews", reviewsArr)
        .put("rtDocs", exportRuntimeDocsImpl())
        .put("speech", SpeechReader.settings(this))
        .put("grading", GradingService.settings(this, includeKey = false))
        .put("bankAutomation", bankAuto)
}

internal fun LocalStore.exportScopedSyncImpl(scopes: Set<String>): JSONObject {
    val validScopes = LocalStore.normalizeSyncScopes(scopes)
    require(validScopes.isNotEmpty()) { "请至少选择一项需要同步的内容" }
    ensureDefaultChild()
    val source = JSONObject()
        .put("format", "studyontv-backup")
        .put("version", 1)
        .put("exportedAt", System.currentTimeMillis())
        .put("appVersion", BuildConfig.VERSION_NAME)
    if ("config" in validScopes) {
        source.put("children", children())
        val kvObj = JSONObject()
        readableDatabase.rawQuery("SELECT k,v FROM kv", null).use { c ->
            while (c.moveToNext()) {
                val k = c.getString(0) ?: continue
                if (!LocalStore.isConfigSyncKvKey(k)) continue
                kvObj.put(k, inlineKvMediaForBackup(mediaDir, k, c.getString(1) ?: ""))
            }
        }
        source.put("kv", kvObj)
    }
    if ("questions" in validScopes) {
        val exportedQuestions = JSONArray()
        val all = readQuestions(
            "SELECT questions.*,0 AS presented,0 AS answered_count,0 AS correct_count,-1 AS last_correct FROM questions ORDER BY rowid ASC",
            emptyArray()
        )
        for (i in 0 until all.length()) {
            val q = MediaStore.inlineQuestionMedia(mediaDir, all.getJSONObject(i))
            q.remove("stats")
            exportedQuestions.put(q)
        }
        source.put("questions", exportedQuestions)
    }
    if ("speech" in validScopes) {
        source.put("speech", SpeechReader.settings(this))
    }
    if ("grading" in validScopes) {
        source.put("grading", GradingService.settings(this, includeKey = false))
    }
    return LocalStore.buildScopedSyncPayload(source, validScopes)
}
