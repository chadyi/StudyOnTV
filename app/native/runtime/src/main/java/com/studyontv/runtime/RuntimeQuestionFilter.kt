package com.studyontv.runtime

import com.studyontv.host.HostBridge
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 热更内核侧题库「仅看已暂停」查询与「一键恢复全部已暂停题目」路由补丁：
 * 让已发版的 `v0.7.3` 设备（hostApi = 5）无需重装主包即可支持 `pausedOnly=1` 与 `allPaused=true`，
 * 并按 500 题分页回环扫描宿主接口，确保超大题库也不会撞上 4 MB 单次响应上限。
 */
internal object RuntimeQuestionFilter {
    private const val CHUNK_SIZE = 500
    private const val MAX_SCAN = 50_000
    private const val PAUSE_BATCH_SIZE = 2_000
    private val FILTER_KEYS = listOf("subject", "level", "bank", "search", "type", "difficulty", "answerStatus", "wrong", "sort", "inlineMedia")

    fun intercept(request: RuntimeApiRequest, bridge: HostBridge?): RuntimeApiResponse? {
        if (!request.isParent || bridge == null) return null
        if (request.method == "GET" && request.path == "/api/questions") {
            val singleId = request.query["id"]?.trim().orEmpty()
            if (singleId.isNotEmpty()) return handleSingleById(request, singleId, bridge)
            val pausedOnly = request.query["pausedOnly"] == "1" || request.query["status"] == "paused"
            val inScope = request.query["inScope"] == "1"
            if (!pausedOnly && !inScope) return null
            if (inScope && !pausedOnly) return handleInScopeList(request, bridge)
            return handlePausedOnlyList(request, bridge, inScope)
        }
        if (request.method == "POST" && request.path == "/api/questions/pause") {
            val input = try { JSONObject(request.body.ifBlank { "{}" }) } catch (_: Exception) { return null }
            if (!input.optBoolean("allPaused", false)) return null
            return handleRestoreAllPaused(request, input, bridge)
        }
        return null
    }

    internal fun buildForwardedQuery(
        params: Map<String, String>,
        limit: Int,
        offset: Int,
        enabledOnly: Boolean = false
    ): String {
        val parts = ArrayList<String>(FILTER_KEYS.size + 4)
        parts.add(if (enabledOnly) "enabledOnly=true" else "enabledOnly=false")
        parts.add("limit=$limit")
        parts.add("offset=$offset")
        val rawSort = params["sort"]?.trim().orEmpty()
        val safeSort = if (rawSort.isEmpty() || rawSort == "random") "newest" else rawSort
        parts.add("sort=${URLEncoder.encode(safeSort, "UTF-8")}")
        for (k in FILTER_KEYS) {
            if (k == "sort") continue
            val v = params[k]?.trim().orEmpty()
            if (v.isNotEmpty()) {
                parts.add("${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}")
            }
        }
        return parts.joinToString("&")
    }

    private fun resolveScopeMatcher(bridge: HostBridge): RuntimeScopeMatcher.Spec? {
        val cfg = try { JSONObject(bridge.configJson()) } catch (_: Exception) { return null }
        if (!RuntimeScopeMatcher.hasAnyScopeConfig(cfg)) return null
        val metaRaw = bridge.localApi("GET", "/api/questions/meta", "", asParent = true, bypassIntercept = true)
        val metaEnv = try { JSONObject(metaRaw) } catch (_: Exception) { return null }
        if (metaEnv.optInt("status", 0) !in 200..299) return null
        val metaBody = try { JSONObject(metaEnv.optString("body")) } catch (_: Exception) { return null }
        val banksArr = metaBody.optJSONArray("banks") ?: JSONArray()
        val existingBanks = HashSet<String>(banksArr.length())
        for (i in 0 until banksArr.length()) {
            val b = banksArr.optString(i).trim()
            if (b.isNotEmpty()) existingBanks.add(b)
        }
        val spec = RuntimeScopeMatcher.fromConfig(cfg, existingBanks)
        return if (spec.isUnrestricted) null else spec
    }

    private fun scanQuestions(
        bridge: HostBridge,
        filterParams: Map<String, String>,
        pausedOnly: Boolean,
        scopeSpec: RuntimeScopeMatcher.Spec?
    ): Pair<List<JSONObject>, String>? {
        val matched = ArrayList<JSONObject>()
        var activeChild = ""
        var offset = 0
        while (offset < MAX_SCAN) {
            val q = buildForwardedQuery(filterParams, CHUNK_SIZE, offset, enabledOnly = !pausedOnly)
            val raw = bridge.localApi("GET", "/api/questions?$q", "", asParent = true, bypassIntercept = true)
            val env = try { JSONObject(raw) } catch (_: Exception) { return null }
            if (env.optInt("status", 0) !in 200..299) return null
            val page = try { JSONObject(env.optString("body")) } catch (_: Exception) { return null }
            if (activeChild.isEmpty()) activeChild = page.optString("activeChild", "")
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                if (pausedOnly && item.optBoolean("enabled", true)) continue
                if (scopeSpec != null && !scopeSpec.matches(
                        item.optString("bank"),
                        item.optString("subject"),
                        item.optString("level")
                    )
                ) continue
                matched.add(item)
            }
            val total = page.optInt("total", 0)
            offset += items.length()
            if (items.length() < CHUNK_SIZE || offset >= total) break
        }
        return matched to activeChild
    }

    private fun handleSingleById(
        request: RuntimeApiRequest,
        singleId: String,
        bridge: HostBridge
    ): RuntimeApiResponse? {
        val probeRaw = bridge.localApi(
            "GET",
            "/api/questions?id=${URLEncoder.encode(singleId, "UTF-8")}",
            "",
            asParent = true,
            bypassIntercept = true
        )
        val probeEnv = try { JSONObject(probeRaw) } catch (_: Exception) { null }
        if (probeEnv != null && probeEnv.optInt("status", 0) in 200..299) {
            val probeBody = probeEnv.optString("body")
            val parsed = try { JSONObject(probeBody) } catch (_: Exception) { null }
            if (parsed?.optBoolean("byId", false) == true) {
                return RuntimeApiResponse(probeEnv.optInt("status", 200), probeBody)
            }
        }
        val bankHint = request.query["bank"]?.trim().orEmpty().takeIf { it.isNotEmpty() && it != "默认题库" }
        val attempts = if (bankHint != null) listOf(mapOf("bank" to bankHint), emptyMap()) else listOf(emptyMap())
        var activeChild = ""
        for (params in attempts) {
            var offset = 0
            while (offset < MAX_SCAN) {
                val q = buildForwardedQuery(params, CHUNK_SIZE, offset, enabledOnly = false)
                val raw = bridge.localApi("GET", "/api/questions?$q", "", asParent = true, bypassIntercept = true)
                val env = try { JSONObject(raw) } catch (_: Exception) { return null }
                if (env.optInt("status", 0) !in 200..299) return null
                val page = try { JSONObject(env.optString("body")) } catch (_: Exception) { return null }
                if (activeChild.isEmpty()) activeChild = page.optString("activeChild", "")
                val items = page.optJSONArray("items") ?: break
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (item.optString("id") == singleId) {
                        val out = JSONObject()
                            .put("items", JSONArray().put(item))
                            .put("total", 1).put("offset", 0).put("limit", 1)
                            .put("activeChild", activeChild).put("byId", true)
                        return RuntimeApiResponse(200, out.toString())
                    }
                }
                val total = page.optInt("total", 0)
                offset += items.length()
                if (items.length() < CHUNK_SIZE || offset >= total) break
            }
        }
        val empty = JSONObject()
            .put("items", JSONArray())
            .put("total", 0).put("offset", 0).put("limit", 1)
            .put("activeChild", activeChild).put("byId", true)
        return RuntimeApiResponse(200, empty.toString())
    }

    private fun handleInScopeList(request: RuntimeApiRequest, bridge: HostBridge): RuntimeApiResponse? {
        val scopeSpec = resolveScopeMatcher(bridge) ?: return null
        val directQuery = request.query.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val probeRaw = bridge.localApi("GET", "/api/questions?$directQuery", "", asParent = true, bypassIntercept = true)
        val probeEnv = try { JSONObject(probeRaw) } catch (_: Exception) { null }
        if (probeEnv != null && probeEnv.optInt("status", 0) in 200..299) {
            val probeBody = probeEnv.optString("body")
            val parsed = try { JSONObject(probeBody) } catch (_: Exception) { null }
            if (parsed?.optBoolean("scopeFiltered", false) == true) {
                return RuntimeApiResponse(probeEnv.optInt("status", 200), probeBody)
            }
        }
        val scanned = scanQuestions(bridge, request.query, pausedOnly = false, scopeSpec = scopeSpec) ?: return null
        return buildPagedResponse(scanned.first, scanned.second, request.query, scopeFiltered = true)
    }

    private fun handlePausedOnlyList(
        request: RuntimeApiRequest,
        bridge: HostBridge,
        inScope: Boolean
    ): RuntimeApiResponse? {
        val scopeSpec = if (inScope) resolveScopeMatcher(bridge) else null
        val scanned = scanQuestions(bridge, request.query, pausedOnly = true, scopeSpec = scopeSpec) ?: return null
        return buildPagedResponse(scanned.first, scanned.second, request.query, scopeFiltered = scopeSpec != null)
    }

    private fun buildPagedResponse(
        items: List<JSONObject>,
        activeChild: String,
        query: Map<String, String>,
        scopeFiltered: Boolean
    ): RuntimeApiResponse {
        val limit = (query["limit"]?.toIntOrNull() ?: 500).coerceIn(1, MAX_SCAN)
        val offset = (query["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)
        val sliced = JSONArray()
        val end = minOf(items.size, offset + limit)
        if (offset < end) {
            for (i in offset until end) sliced.put(items[i])
        }
        val out = JSONObject()
            .put("items", sliced)
            .put("total", items.size)
            .put("offset", offset)
            .put("limit", limit)
            .put("activeChild", activeChild)
        if (scopeFiltered) out.put("scopeFiltered", true)
        return RuntimeApiResponse(200, out.toString())
    }

    private fun handleRestoreAllPaused(
        request: RuntimeApiRequest,
        input: JSONObject,
        bridge: HostBridge
    ): RuntimeApiResponse? {
        val enabled = input.optBoolean("enabled", true)
        val filters = HashMap<String, String>()
        for (k in listOf("subject", "level", "bank", "search", "type", "difficulty", "answerStatus")) {
            val v = input.optString(k).trim()
            if (v.isNotEmpty() && v != "all") filters[k] = v
        }
        if (input.optBoolean("wrong", false) || filters["answerStatus"] == "wrong") {
            filters["wrong"] = "1"
            filters.remove("answerStatus")
        }
        val scanned = scanQuestions(bridge, filters, pausedOnly = true, scopeSpec = null) ?: return null
        val ids = scanned.first.mapNotNull { it.optString("id").takeIf { id -> id.isNotEmpty() } }
        if (ids.isEmpty()) {
            return RuntimeApiResponse(200, JSONObject().put("ok", true).put("updated", 0).toString())
        }
        val expectedChild = request.query["expectedChild"]?.trim().orEmpty()
        val path = if (expectedChild.isNotEmpty()) {
            "/api/questions/pause?expectedChild=${URLEncoder.encode(expectedChild, "UTF-8")}"
        } else {
            "/api/questions/pause"
        }
        var totalUpdated = 0
        var i = 0
        while (i < ids.size) {
            val end = minOf(ids.size, i + PAUSE_BATCH_SIZE)
            val batch = JSONArray()
            for (j in i until end) batch.put(ids[j])
            val body = JSONObject().put("ids", batch).put("enabled", enabled).toString()
            val raw = bridge.localApi("POST", path, body, asParent = true, bypassIntercept = true)
            val env = try { JSONObject(raw) } catch (_: Exception) { return null }
            val status = env.optInt("status", 500)
            if (status !in 200..299) {
                return RuntimeApiResponse(status, env.optString("body").ifBlank { """{"error":"pause_failed"}""" })
            }
            val resObj = try { JSONObject(env.optString("body")) } catch (_: Exception) { JSONObject() }
            totalUpdated += resObj.optInt("updated", 0)
            i = end
        }
        return RuntimeApiResponse(200, JSONObject().put("ok", true).put("updated", totalUpdated).toString())
    }
}
