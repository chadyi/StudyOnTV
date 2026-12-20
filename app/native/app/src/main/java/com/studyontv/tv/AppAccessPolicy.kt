package com.studyontv.tv

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用访问限制策略（按孩子独立配置）：
 * - none：不限制（默认）
 * - blacklist：禁止使用列表中的应用（即便当前有观看余额也会拦截）
 * - allowlist：仅允许使用列表中的应用（只拦截具备桌面入口的第三方应用，绝不误拦系统桌面/输入法/隐藏系统服务）
 */
object AppAccessPolicy {
    const val MODE_NONE = "none"
    const val MODE_BLACKLIST = "blacklist"
    const val MODE_ALLOWLIST = "allowlist"
    val VALID_MODES = setOf(MODE_NONE, MODE_BLACKLIST, MODE_ALLOWLIST)

    private val launchableCache = ConcurrentHashMap<String, Boolean>()
    private val labelCache = ConcurrentHashMap<String, String>()

    fun normalizeMode(raw: String?): String {
        val v = raw?.trim().orEmpty()
        return if (v in VALID_MODES) v else MODE_NONE
    }

    fun restrictedAppsOf(config: JSONObject): Set<String> {
        val array = config.optJSONArray("restrictedApps") ?: return emptySet()
        val out = HashSet<String>(array.length())
        for (i in 0 until array.length()) {
            array.optString(i).trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        return out
    }

    /** 纯函数判定：当前前台包名是否被应用访问限制拦截，策略交由热更内核执行。 */
    internal fun isBlocked(
        mode: String,
        restrictedApps: Set<String>,
        watchWhitelist: Set<String>,
        pkg: String?,
        ownPackage: String,
        supervisionEnabled: Boolean,
        unlimited: Boolean,
        inExemptWindow: Boolean,
        recentlyVerified: Boolean,
        isSystemExempt: Boolean,
        hasLauncherActivity: Boolean
    ): Boolean = RuntimeManager.withFallback {
        it.accessControl.isAppBlocked(
            mode = normalizeMode(mode),
            restrictedApps = restrictedApps,
            watchWhitelist = watchWhitelist,
            pkg = pkg,
            ownPackage = ownPackage,
            supervisionEnabled = supervisionEnabled,
            unlimited = unlimited,
            inExemptWindow = inExemptWindow,
            recentlyVerified = recentlyVerified,
            isSystemExempt = isSystemExempt,
            hasLauncherActivity = hasLauncherActivity
        )
    }

    /** 判断包名是否拥有可见桌面/TV 启动入口，避免 allowlist 模式误杀无图标厂商系统服务。 */
    fun hasLauncherActivity(context: Context, pkg: String): Boolean {
        launchableCache[pkg]?.let { return it }
        val pm = context.packageManager
        val launchable = try {
            pm.getLaunchIntentForPackage(pkg) != null || pm.getLeanbackLaunchIntentForPackage(pkg) != null
        } catch (_: Exception) {
            false
        }
        if (launchableCache.size > 512) launchableCache.clear()
        launchableCache[pkg] = launchable
        return launchable
    }

    fun appLabel(context: Context, pkg: String?): String {
        if (pkg.isNullOrEmpty()) return ""
        labelCache[pkg]?.let { return it }
        val label = try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            pm.getApplicationLabel(info)?.toString()?.trim().orEmpty().ifEmpty { pkg }
        } catch (_: Exception) {
            pkg
        }
        if (labelCache.size > 512) labelCache.clear()
        labelCache[pkg] = label
        return label
    }
}
