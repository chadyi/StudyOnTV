package com.studyontv.runtime

import android.content.Intent
import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.HostBridge
import com.studyontv.host.OsKernel
import org.json.JSONArray
import org.json.JSONObject

/**
 * 锁屏页「不计时应用」直达列表与安全拉起（随 runtime-v* 热更生效）：
 * - 从当前孩子的 `watchWhitelist` 中筛选已安装、可启动且非桌面/系统设置的第三方应用；
 * - 启动前在服务端二次核验白名单归属与当前锁屏原因，绝不绕过强制护眼休息（rest）或家长手动暂停（locked）。
 */
internal object RuntimeExemptApps {
    private const val CACHE_TTL_MS = 30_000L
    private const val MAX_ITEMS = 24
    private const val LAUNCH_GRACE_MS = 4_000L

    @Volatile private var cachedKey: String = ""
    @Volatile private var cachedAtMs: Long = -1L
    @Volatile private var cachedJson: String = "[]"

    internal fun resetInMemoryState() {
        cachedKey = ""
        cachedAtMs = -1L
        cachedJson = "[]"
    }

    internal fun hasWhitelist(config: JSONObject?): Boolean {
        val arr = config?.optJSONArray("watchWhitelist") ?: return false
        for (i in 0 until arr.length()) {
            if (arr.optString(i).trim().isNotEmpty()) return true
        }
        return false
    }

    internal fun resolveLaunchable(
        bridge: HostBridge?,
        kernel: OsKernel?,
        config: JSONObject?,
        accessControl: AccessControlPolicy?
    ): JSONArray {
        val arr = config?.optJSONArray("watchWhitelist") ?: return JSONArray()
        val pkgs = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val pkg = arr.optString(i).trim()
            if (pkg.isNotEmpty() && pkgs.size < 100) pkgs.add(pkg)
        }
        if (pkgs.isEmpty()) return JSONArray()

        val key = pkgs.joinToString(",")
        val now = RuntimeAppDailyLimits.elapsedMsProvider()
        val lastAt = cachedAtMs
        if (key == cachedKey && lastAt >= 0L && now >= lastAt && now - lastAt < CACHE_TTL_MS) {
            return try { JSONArray(cachedJson) } catch (_: Exception) { JSONArray() }
        }

        val out = JSONArray()
        val ctx = kernel?.appContext
        if (ctx != null) {
            val pm = ctx.packageManager
            val ownPkg = ctx.packageName
            val launcherPkg = try {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                pm.resolveActivity(home, 0)?.activityInfo?.packageName
            } catch (_: Throwable) { null }
            for (pkg in pkgs) {
                if (out.length() >= MAX_ITEMS) break
                if (pkg == ownPkg || pkg == launcherPkg) continue
                if (accessControl != null && (accessControl.isKnownSettingsPackage(pkg) || accessControl.isTransientPackage(pkg))) continue
                val launchIntent = try {
                    pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                } catch (_: Throwable) { null }
                if (launchIntent == null) continue
                val label = try {
                    val info = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(info)?.toString()?.trim().orEmpty().take(40)
                } catch (_: Throwable) { "" }
                out.put(JSONObject().put("packageName", pkg).put("label", label.ifEmpty { pkg }))
            }
        } else if (bridge != null) {
            val installedMap = LinkedHashMap<String, String>()
            try {
                val installed = JSONArray(bridge.installedAppsJson())
                for (i in 0 until installed.length()) {
                    val item = installed.optJSONObject(i) ?: continue
                    val pkg = item.optString("packageName").trim()
                    if (pkg.isNotEmpty() && !installedMap.containsKey(pkg)) {
                        installedMap[pkg] = item.optString("label").trim().take(40)
                    }
                }
            } catch (_: Throwable) { }
            for (pkg in pkgs) {
                if (out.length() >= MAX_ITEMS) break
                if (accessControl != null && (accessControl.isKnownSettingsPackage(pkg) || accessControl.isTransientPackage(pkg))) continue
                val label = installedMap[pkg] ?: continue
                out.put(JSONObject().put("packageName", pkg).put("label", label.ifEmpty { pkg }))
            }
        }

        cachedKey = key
        cachedAtMs = now
        cachedJson = out.toString()
        return out
    }

    internal fun launch(
        bridge: HostBridge?,
        kernel: OsKernel?,
        gatePolicy: RuntimeGatePolicy,
        accessControl: AccessControlPolicy,
        payloadJson: String
    ): String {
        if (bridge == null) return err("unavailable")
        val pkg = try { JSONObject(payloadJson).optString("packageName").trim() } catch (_: Throwable) { "" }
        if (pkg.isEmpty()) return err("invalid_package")
        val ownPkg = kernel?.appContext?.packageName
        if (pkg == ownPkg || accessControl.isKnownSettingsPackage(pkg) || accessControl.isTransientPackage(pkg)) {
            return err("forbidden")
        }
        val cfg = try { JSONObject(bridge.configJson()) } catch (_: Throwable) { JSONObject() }
        if (!isInWhitelist(cfg, pkg)) return err("not_whitelisted")

        // 强制护眼休息与家长手动暂停期间禁止借锁屏页启动任何外部应用
        val reason = currentLockReason(bridge)
        if (reason == "rest" || reason == "locked") return err("blocked_by_reason")

        gatePolicy.beginExemptAppLaunchGrace(pkg, graceMs = LAUNCH_GRACE_MS)
        bridge.hideGates()

        val launched = if (kernel != null) {
            launchViaContext(kernel, bridge.isTv(), pkg)
        } else {
            try {
                val res = JSONObject(bridge.performControlAction("launch_app", JSONObject().put("packageName", pkg).toString()))
                res.optBoolean("ok", false)
            } catch (_: Throwable) { false }
        }
        if (!launched) {
            gatePolicy.clearExemptAppLaunchGrace()
            bridge.refreshGateNow()
            return err("launch_failed")
        }
        bridge.log("info", "Gate", "从锁屏页启动不计时应用 pkg=$pkg")
        return JSONObject().put("ok", true).toString()
    }

    private fun launchViaContext(kernel: OsKernel, isTv: Boolean, pkg: String): Boolean = try {
        val ctx = kernel.appContext
        val pm = ctx.packageManager
        val intent = if (isTv) {
            pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
        } else {
            pm.getLaunchIntentForPackage(pkg) ?: pm.getLeanbackLaunchIntentForPackage(pkg)
        }
        if (intent == null) {
            false
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ctx.startActivity(intent)
            true
        }
    } catch (t: Throwable) {
        kernel.log("warn", "Gate", "launch exempt app $pkg failed: ${t.javaClass.simpleName}: ${t.message ?: ""}")
        false
    }

    private fun isInWhitelist(cfg: JSONObject, pkg: String): Boolean {
        val arr = cfg.optJSONArray("watchWhitelist") ?: return false
        for (i in 0 until arr.length()) {
            if (arr.optString(i).trim() == pkg) return true
        }
        return false
    }

    private fun currentLockReason(bridge: HostBridge): String = try {
        val raw = bridge.localApi("GET", "/api/learning/state", "", asParent = false, bypassIntercept = true)
        val env = JSONObject(raw)
        if (env.optInt("status", 0) !in 200..299) ""
        else JSONObject(env.optString("body")).optJSONObject("learning")?.optString("reason").orEmpty()
    } catch (_: Throwable) { "" }

    private fun err(code: String): String = JSONObject().put("ok", false).put("error", code).toString()
}
