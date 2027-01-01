package com.studyontv.runtime

import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.HostBridge
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 热更内核配置兼容与扩展状态层：
 * - 补齐旧主包尚不认识的新增配置字段（learningColor、learningStyle、appDailyLimits、restImageMode、restImage），
 *   按孩子隔离持久化在运行时 KV 中，升级到原生支持的新主包后自动让位并清理旧 KV；
 * - 在 `/api/state` 与 `/api/learning/state` 中附带今日应用已用时长与限时拦截详情。
 */
internal object RuntimeConfigCompat {
    private val LEARNING_COLORS = listOf("green", "teal", "blue", "violet", "clay", "honey", "mono")
    private val LEARNING_STYLES = listOf("lines", "split", "cards", "book")
    private val REST_IMAGE_MODES = listOf("vista", "custom", "none")
    private val RASTER_MEDIA_PATH_RE = Regex("^/api/media/[0-9a-f]{64}\\.(webp|jpg|png|gif)$")
    private const val MAX_REST_IMAGE_DATA_URL_LEN = 2_000_000
    private const val KV_COLOR = "rt_cfg_learning_color"
    private const val KV_STYLE = "rt_cfg_learning_style"
    private const val KV_REST_IMAGE_MODE = "rt_cfg_rest_image_mode"
    private const val KV_REST_IMAGE = "rt_cfg_rest_image"

    fun intercept(
        request: RuntimeApiRequest,
        bridge: HostBridge?,
        accessControl: AccessControlPolicy? = null
    ): RuntimeApiResponse? {
        if (bridge == null) return null
        if (request.method == "PUT" && request.path == "/api/config") {
            if (!request.isParent) return null
            return handlePutConfig(request, bridge)
        }
        if (request.method == "GET" && (request.path == "/api/state" || request.path == "/api/learning/state")) {
            if (request.path == "/api/learning/state" && !request.isDevice) return null
            return handleGetState(request, bridge, accessControl)
        }
        return null
    }

    private fun handlePutConfig(request: RuntimeApiRequest, bridge: HostBridge): RuntimeApiResponse? {
        val input = try { JSONObject(request.body) } catch (_: Exception) { return null }
        val hasColor = input.has("learningColor")
        val hasStyle = input.has("learningStyle")
        val hasLimits = input.has("appDailyLimits")
        val hasRestMode = input.has("restImageMode")
        val hasRestImage = input.has("restImage")
        val reqColor = if (hasColor) input.optString("learningColor") else ""
        val reqStyle = if (hasStyle) input.optString("learningStyle") else ""
        val reqRestMode = if (hasRestMode) input.optString("restImageMode").trim() else ""
        if (hasColor && reqColor !in LEARNING_COLORS) {
            return err(400, "bad_request", "未知的学习页颜色")
        }
        if (hasStyle && reqStyle !in LEARNING_STYLES) {
            return err(400, "bad_request", "未知的学习页样式")
        }
        if (hasRestMode && reqRestMode !in REST_IMAGE_MODES) {
            return err(400, "bad_request", "未知的休息画面模式")
        }
        var forwardBody = request.body
        val reqRestImage: String? = if (hasRestImage) {
            val raw = input.optString("restImage").trim()
            when {
                raw.isEmpty() -> ""
                isRasterMediaPath(raw) -> raw
                isRasterDataUrl(raw) -> {
                    val savedPath = bridge.saveMedia(raw, "")
                    if (!isRasterMediaPath(savedPath)) {
                        return err(400, "bad_request", "休息图片保存失败，请更换图片重试")
                    }
                    // 把大图 Data URL 落盘换成短路径后再转发宿主，避免大负载重复穿越并兼容旧宿主
                    input.put("restImage", savedPath)
                    forwardBody = input.toString()
                    savedPath
                }
                else -> return err(400, "bad_request", "休息图片仅支持本地上传的 JPG、PNG、WebP 或 GIF 图片")
            }
        } else null
        val reqLimits: JSONObject? = if (hasLimits) {
            val raw = input.optJSONObject("appDailyLimits")
                ?: return err(400, "bad_request", "应用每日限时格式不正确")
            try {
                RuntimeAppDailyLimits.validateAndNormalize(raw)
            } catch (e: IllegalArgumentException) {
                return err(400, "bad_request", e.message ?: "应用每日限时格式不正确")
            }
        } else null

        val savedColor = bridge.kvGet(KV_COLOR, childScoped = true)
        val savedStyle = bridge.kvGet(KV_STYLE, childScoped = true)
        val savedLimits = bridge.kvGet(RuntimeAppDailyLimits.KV_LIMITS_COMPAT, childScoped = true)
        val savedRestMode = bridge.kvGet(KV_REST_IMAGE_MODE, childScoped = true)
        val savedRestImage = bridge.kvGet(KV_REST_IMAGE, childScoped = true)
        if (!hasColor && !hasStyle && !hasLimits && !hasRestMode && !hasRestImage &&
            savedColor.isEmpty() && savedStyle.isEmpty() && savedLimits.isEmpty() &&
            savedRestMode.isEmpty() && savedRestImage.isEmpty()
        ) return null

        val env = callHost(bridge, "PUT", "/api/config", forwardBody, asParent = true) ?: return null
        val status = env.optInt("status", 0)
        val body = env.optString("body")
        if (status !in 200..299) return RuntimeApiResponse(status.takeIf { it > 0 } ?: 500, body)
        val resp = try { JSONObject(body) } catch (_: Exception) { return RuntimeApiResponse(status, body) }
        val cfg = resp.optJSONObject("config") ?: return RuntimeApiResponse(status, body)

        if (cfg.has("learningColor") && cfg.has("learningStyle")) {
            if (savedColor.isNotEmpty()) bridge.kvRemove(KV_COLOR, childScoped = true)
            if (savedStyle.isNotEmpty()) bridge.kvRemove(KV_STYLE, childScoped = true)
        } else {
            val nextColor = if (hasColor) reqColor else savedColor.takeIf { it in LEARNING_COLORS } ?: LEARNING_COLORS.first()
            val nextStyle = if (hasStyle) reqStyle else savedStyle.takeIf { it in LEARNING_STYLES } ?: LEARNING_STYLES.first()
            if (hasColor) bridge.kvSet(KV_COLOR, nextColor, childScoped = true)
            if (hasStyle) bridge.kvSet(KV_STYLE, nextStyle, childScoped = true)
            if (!cfg.has("learningColor")) cfg.put("learningColor", nextColor)
            if (!cfg.has("learningStyle")) cfg.put("learningStyle", nextStyle)
        }

        if (cfg.has("restImageMode") && cfg.has("restImage")) {
            if (savedRestMode.isNotEmpty()) bridge.kvRemove(KV_REST_IMAGE_MODE, childScoped = true)
            if (savedRestImage.isNotEmpty()) bridge.kvRemove(KV_REST_IMAGE, childScoped = true)
        } else if (hasRestMode || hasRestImage || savedRestMode.isNotEmpty() || savedRestImage.isNotEmpty()) {
            val nextRestMode = if (hasRestMode) reqRestMode else savedRestMode.takeIf { it in REST_IMAGE_MODES } ?: REST_IMAGE_MODES.first()
            val nextRestImage = if (hasRestImage) reqRestImage.orEmpty() else savedRestImage.takeIf { isRasterMediaPath(it) }.orEmpty()
            if (hasRestMode) {
                if (nextRestMode == REST_IMAGE_MODES.first()) bridge.kvRemove(KV_REST_IMAGE_MODE, childScoped = true)
                else bridge.kvSet(KV_REST_IMAGE_MODE, nextRestMode, childScoped = true)
            }
            if (hasRestImage) {
                if (nextRestImage.isEmpty()) bridge.kvRemove(KV_REST_IMAGE, childScoped = true)
                else bridge.kvSet(KV_REST_IMAGE, nextRestImage, childScoped = true)
            }
            if (!cfg.has("restImageMode")) cfg.put("restImageMode", nextRestMode)
            if (!cfg.has("restImage")) cfg.put("restImage", nextRestImage)
        }

        if (cfg.has("appDailyLimits")) {
            val hostLimits = cfg.optJSONObject("appDailyLimits")
            if (hasLimits || (hostLimits != null && hostLimits.length() > 0)) {
                if (savedLimits.isNotEmpty()) bridge.kvRemove(RuntimeAppDailyLimits.KV_LIMITS_COMPAT, childScoped = true)
            } else if (savedLimits.isNotEmpty()) {
                cfg.put("appDailyLimits", parseSavedLimits(savedLimits))
            }
        } else if (hasLimits || savedLimits.isNotEmpty()) {
            val nextLimits = reqLimits ?: parseSavedLimits(savedLimits)
            if (hasLimits) {
                if (nextLimits.length() == 0) bridge.kvRemove(RuntimeAppDailyLimits.KV_LIMITS_COMPAT, childScoped = true)
                else bridge.kvSet(RuntimeAppDailyLimits.KV_LIMITS_COMPAT, nextLimits.toString(), childScoped = true)
            }
            cfg.put("appDailyLimits", nextLimits)
            // 旧宿主未把 appDailyLimits 当作自身字段变更，主动刷新一次门卫确保改限额后秒级生效
            if (hasLimits) bridge.refreshGateNow()
        }
        return RuntimeApiResponse(status, resp.toString())
    }

    private fun handleGetState(
        request: RuntimeApiRequest,
        bridge: HostBridge,
        accessControl: AccessControlPolicy?
    ): RuntimeApiResponse? {
        val savedColor = bridge.kvGet(KV_COLOR, childScoped = true)
        val savedStyle = bridge.kvGet(KV_STYLE, childScoped = true)
        val savedLimits = bridge.kvGet(RuntimeAppDailyLimits.KV_LIMITS_COMPAT, childScoped = true)
        val savedRestMode = bridge.kvGet(KV_REST_IMAGE_MODE, childScoped = true)
        val savedRestImage = bridge.kvGet(KV_REST_IMAGE, childScoped = true)
        val hasLimits = savedLimits.isNotEmpty() || RuntimeAppDailyLimits.limitsOf(bridge).isNotEmpty()
        val hasWhitelist = RuntimeExemptApps.hasWhitelist(try { JSONObject(bridge.configJson()) } catch (_: Exception) { null })
        val wantRestricted = request.query["restricted"] == "1"
        if (savedColor.isEmpty() && savedStyle.isEmpty() && savedRestMode.isEmpty() &&
            savedRestImage.isEmpty() && !hasLimits && !hasWhitelist && !wantRestricted
        ) return null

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
        if (!cfg.has("restImageMode")) {
            cfg.put("restImageMode", savedRestMode.takeIf { it in REST_IMAGE_MODES } ?: REST_IMAGE_MODES.first())
        }
        if (!cfg.has("restImage")) {
            cfg.put("restImage", savedRestImage.takeIf { isRasterMediaPath(it) }.orEmpty())
        }
        val cfgLimits = cfg.optJSONObject("appDailyLimits")
        if (savedLimits.isNotEmpty() && (cfgLimits == null || cfgLimits.length() == 0)) {
            cfg.put("appDailyLimits", parseSavedLimits(savedLimits))
        }
        val learningObj = resp.optJSONObject("learning")
        val ovMode = learningObj?.optJSONObject("override")?.optString("mode")
        val bypassRestricted = !cfg.optBoolean("supervisionEnabled", true) ||
            ovMode == "unlock" || ovMode == "indefinite" ||
            learningObj?.optJSONObject("activePoint")?.optString("mode") == "exempt"
        if (bypassRestricted) {
            resp.remove("restrictedApp")
            RuntimeAppDailyLimits.clearLastBlocked()
        } else if (wantRestricted && resp.optJSONObject("restrictedApp") == null) {
            RuntimeAppDailyLimits.activeBlockedInfoForGate(bridge, cfg, learningObj)
                ?.let { resp.put("restrictedApp", it) }
        }
        if (hasLimits) {
            if (!bypassRestricted) {
                RuntimeAppDailyLimits.enrichRestrictedApp(bridge, resp.optJSONObject("restrictedApp"), cfg)
            }
            if (request.path == "/api/state") {
                resp.put("appUsageToday", RuntimeAppDailyLimits.usageSecondsSnapshot(bridge))
            }
        }
        if (hasWhitelist || RuntimeExemptApps.hasWhitelist(cfg)) {
            val exemptApps = RuntimeExemptApps.resolveLaunchable(
                bridge = bridge,
                kernel = RuntimeOsController.currentKernel(),
                config = cfg,
                accessControl = accessControl
            )
            if (exemptApps.length() > 0) resp.put("exemptApps", exemptApps)
        }
        return RuntimeApiResponse(status, resp.toString())
    }

    private fun isRasterMediaPath(value: String): Boolean = RASTER_MEDIA_PATH_RE.matches(value.trim())

    private fun isRasterDataUrl(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.length > MAX_REST_IMAGE_DATA_URL_LEN) return false
        val prefix = "data:image/"
        val marker = ";base64,"
        val idx = trimmed.indexOf(marker, ignoreCase = true)
        if (!trimmed.startsWith(prefix, ignoreCase = true) || idx <= prefix.length) return false
        val subtype = trimmed.substring(prefix.length, idx).substringBefore(';').trim().lowercase(java.util.Locale.US)
        return subtype == "png" || subtype == "jpeg" || subtype == "jpg" || subtype == "webp" || subtype == "gif"
    }

    private fun parseSavedLimits(raw: String): JSONObject {
        val obj = try { JSONObject(raw) } catch (_: Exception) { null }
        val out = JSONObject()
        for ((k, v) in RuntimeAppDailyLimits.sanitize(obj)) out.put(k, v)
        return out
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
