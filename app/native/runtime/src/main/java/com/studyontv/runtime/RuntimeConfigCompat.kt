package com.studyontv.runtime

import com.studyontv.host.HostBridge
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 热更内核配置兼容层：
 * 补齐 `v0.7.3` / `v0.7.4` 宿主尚不认识的新增学习页外观字段（learningColor、learningStyle），
 * 按孩子隔离持久化在运行时 KV 中并在配置与状态接口里回填；升级到原生支持的新主包后自动让位并清理旧 KV。
 */
internal object RuntimeConfigCompat {
    private val LEARNING_COLORS = listOf("green", "teal", "blue", "violet", "clay", "honey", "mono")
    private val LEARNING_STYLES = listOf("lines", "split", "cards", "book")
    private const val KV_COLOR = "cfg_learning_color"
    private const val KV_STYLE = "cfg_learning_style"

    fun intercept(request: RuntimeApiRequest, bridge: HostBridge?): RuntimeApiResponse? {
        if (bridge == null) return null
        if (request.method == "PUT" && request.path == "/api/config") {
            if (!request.isParent) return null
            return handlePutConfig(request, bridge)
        }
        if (request.method == "GET" && (request.path == "/api/state" || request.path == "/api/learning/state")) {
            if (request.path == "/api/learning/state" && !request.isDevice) return null
            return handleGetState(request, bridge)
        }
        return null
    }

    private fun handlePutConfig(request: RuntimeApiRequest, bridge: HostBridge): RuntimeApiResponse? {
        val input = try { JSONObject(request.body) } catch (_: Exception) { return null }
        val hasColor = input.has("learningColor")
        val hasStyle = input.has("learningStyle")
        val reqColor = if (hasColor) input.optString("learningColor") else ""
        val reqStyle = if (hasStyle) input.optString("learningStyle") else ""
        if (hasColor && reqColor !in LEARNING_COLORS) {
            return err(400, "bad_request", "未知的学习页颜色")
        }
        if (hasStyle && reqStyle !in LEARNING_STYLES) {
            return err(400, "bad_request", "未知的学习页样式")
        }
        val savedColor = bridge.kvGet(KV_COLOR, childScoped = true)
        val savedStyle = bridge.kvGet(KV_STYLE, childScoped = true)
        if (!hasColor && !hasStyle && savedColor.isEmpty() && savedStyle.isEmpty()) return null

        val env = callHost(bridge, "PUT", "/api/config", request.body, asParent = true) ?: return null
        val status = env.optInt("status", 0)
        val body = env.optString("body")
        if (status !in 200..299) return RuntimeApiResponse(status.takeIf { it > 0 } ?: 500, body)
        val resp = try { JSONObject(body) } catch (_: Exception) { return RuntimeApiResponse(status, body) }
        val cfg = resp.optJSONObject("config") ?: return RuntimeApiResponse(status, body)

        if (cfg.has("learningColor") && cfg.has("learningStyle")) {
            if (savedColor.isNotEmpty()) bridge.kvRemove(KV_COLOR, childScoped = true)
            if (savedStyle.isNotEmpty()) bridge.kvRemove(KV_STYLE, childScoped = true)
            return RuntimeApiResponse(status, resp.toString())
        }

        val nextColor = if (hasColor) reqColor else savedColor.takeIf { it in LEARNING_COLORS } ?: LEARNING_COLORS.first()
        val nextStyle = if (hasStyle) reqStyle else savedStyle.takeIf { it in LEARNING_STYLES } ?: LEARNING_STYLES.first()
        if (hasColor) bridge.kvSet(KV_COLOR, nextColor, childScoped = true)
        if (hasStyle) bridge.kvSet(KV_STYLE, nextStyle, childScoped = true)
        if (!cfg.has("learningColor")) cfg.put("learningColor", nextColor)
        if (!cfg.has("learningStyle")) cfg.put("learningStyle", nextStyle)
        return RuntimeApiResponse(status, resp.toString())
    }

    private fun handleGetState(request: RuntimeApiRequest, bridge: HostBridge): RuntimeApiResponse? {
        val savedColor = bridge.kvGet(KV_COLOR, childScoped = true)
        val savedStyle = bridge.kvGet(KV_STYLE, childScoped = true)
        if (savedColor.isEmpty() && savedStyle.isEmpty()) return null

        val fullPath = buildPathWithQuery(request.path, request.query)
        val asParent = request.path == "/api/state" && request.isParent
        val env = callHost(bridge, "GET", fullPath, "", asParent = asParent) ?: return null
        val status = env.optInt("status", 0)
        val body = env.optString("body")
        if (status !in 200..299) return RuntimeApiResponse(status.takeIf { it > 0 } ?: 500, body)
        val resp = try { JSONObject(body) } catch (_: Exception) { return RuntimeApiResponse(status, body) }
        val cfg = resp.optJSONObject("config") ?: return RuntimeApiResponse(status, body)

        if (!cfg.has("learningColor")) {
            cfg.put("learningColor", savedColor.takeIf { it in LEARNING_COLORS } ?: LEARNING_COLORS.first())
        }
        if (!cfg.has("learningStyle")) {
            cfg.put("learningStyle", savedStyle.takeIf { it in LEARNING_STYLES } ?: LEARNING_STYLES.first())
        }
        return RuntimeApiResponse(status, resp.toString())
    }

    private fun callHost(
        bridge: HostBridge,
        method: String,
        path: String,
        body: String,
        asParent: Boolean
    ): JSONObject? {
        val raw = bridge.localApi(method, path, body, asParent = asParent, bypassIntercept = true)
        return try { JSONObject(raw) } catch (_: Exception) { null }
    }

    private fun buildPathWithQuery(path: String, query: Map<String, String>): String {
        if (query.isEmpty()) return path
        val qs = query.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$path?$qs"
    }

    private fun err(code: Int, error: String, message: String) =
        RuntimeApiResponse(code, JSONObject().put("error", error).put("message", message).toString())
}
