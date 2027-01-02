package com.studyontv.runtime

import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.HostBridge
import org.json.JSONObject
import java.util.Locale

/**
 * 厂商安全中心列表、系统临时浮窗识别、防卸载清理与黑白名单规则，随 runtime-v* 热更生效。
 */
internal class RuntimeAccessControlPolicy(
    private val bridgeProvider: () -> HostBridge? = { null }
) : AccessControlPolicy {
    @Volatile internal var observedClassProvider: (String?) -> String? = { null }

    companion object {
        private const val MODE_BLACKLIST = "blacklist"
        private const val MODE_ALLOWLIST = "allowlist"
        private const val TAMPER_CLEAR_GUARD_MS = 1_500L
        private const val TAMPER_MAX_DURATION_MS = 60_000L
        private const val STICKY_PAUSED_FRESH_WINDOW_MS = 3_500L
        private const val OVERRIDE_CACHE_TTL_MS = 1_500L

        private val CORE_SETTINGS = setOf(
            "com.android.settings",
            "com.android.tv.settings",
            "com.google.android.tv.settings",
            "com.samsung.accessibility",
            "com.xiaomi.mitv.settings",
            "com.tcl.settings",
            "com.coocaa.os.softsettings",
            "com.dangbei.leard.settings"
        )

        private val VENDOR_SECURITY_CENTERS = setOf(
            "com.miui.securitycenter",
            "com.miui.securitymanager",
            "com.miui.guardprovider",
            "com.lbe.security.miui",
            "com.coloros.safecenter",
            "com.oplus.safecenter",
            "com.oplus.appdetail",
            "com.vivo.permissionmanager",
            "com.iqoo.secure",
            "com.huawei.systemmanager",
            "com.hihonor.systemmanager",
            "com.zui.safecenter",
            "com.xiaomi.mitv.tvmanager",
            "com.tcl.guard",
            "com.changhong.cuk.CHAppManager",
            "com.coocaa.tvmanager",
            "com.yunpan.appmanage",
            "com.hisense.vidaaassistant"
        )

        private val KNOWN_SETTINGS = CORE_SETTINGS + VENDOR_SECURITY_CENTERS

        private val TRANSIENT_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )
    }

    override fun isVendorSecurityCenter(pkg: String?): Boolean =
        pkg != null && pkg in VENDOR_SECURITY_CENTERS

    override fun isKnownSettingsPackage(pkg: String?): Boolean =
        pkg != null && pkg in KNOWN_SETTINGS

    override fun isTransientPackage(pkg: String?): Boolean =
        pkg != null && pkg in TRANSIENT_PACKAGES

    override fun isTransientClassName(className: String?): Boolean {
        if (className.isNullOrBlank()) return false
        val simple = className.substringAfterLast('.').substringBefore('$').lowercase(Locale.US)
        return simple.contains("volumedialog") ||
            simple.contains("volumepanel") ||
            simple.contains("volumepopup") ||
            simple.contains("volumebar") ||
            simple.contains("volumeoverlay") ||
            simple.contains("volumetoast") ||
            simple.contains("volumeui") ||
            simple.contains("mutedialog") ||
            simple.contains("brightnessdialog") ||
            simple.contains("brightnesspanel") ||
            simple.contains("brightnessbar") ||
            simple.contains("brightnesspopup")
    }

    @Volatile private var pausedStickyWhitelistSinceMs: Long = 0L
    @Volatile private var pausedStickyWhitelistLastSeenMs: Long = 0L
    @Volatile private var cachedTempUnlocked: Boolean = false
    @Volatile private var cachedTempUnlockAtMs: Long = -1L
    @Volatile private var forceRefreshOverrideUntilMs: Long = 0L
    @Volatile private var suppressRecentlyVerifiedUntilMs: Long = 0L

    internal fun resetStickyState() {
        pausedStickyWhitelistSinceMs = 0L
        pausedStickyWhitelistLastSeenMs = 0L
        cachedTempUnlocked = false
        cachedTempUnlockAtMs = -1L
        forceRefreshOverrideUntilMs = 0L
        suppressRecentlyVerifiedUntilMs = 0L
    }

    /** 家长在手机端恢复管控或立即锁定时抑制旧本机验密宽限，确保黑白名单无需重装主包即可立刻生效。 */
    internal fun suppressRecentlyVerified(durationMs: Long = 125_000L) {
        val now = RuntimeAppDailyLimits.elapsedMsProvider()
        suppressRecentlyVerifiedUntilMs = if (durationMs > 0L) now + durationMs else 0L
    }

    internal fun clearRecentlyVerifiedSuppression() {
        suppressRecentlyVerifiedUntilMs = 0L
    }

    /** 家长触发临时解锁、恢复管控或切孩子时立即失效缓存，避免受限应用放行或回锁出现延迟。 */
    internal fun invalidateOverrideCache(forceRefreshWindowMs: Long = 2_500L) {
        val now = RuntimeAppDailyLimits.elapsedMsProvider()
        cachedTempUnlocked = false
        cachedTempUnlockAtMs = -1L
        forceRefreshOverrideUntilMs = if (forceRefreshWindowMs > 0L) now + forceRefreshWindowMs else 0L
    }

    internal fun isParentTempUnlocked(bridge: HostBridge?): Boolean {
        if (bridge == null) return false
        val now = RuntimeAppDailyLimits.elapsedMsProvider()
        val bypassCache = forceRefreshOverrideUntilMs > 0L && now < forceRefreshOverrideUntilMs
        val lastAt = cachedTempUnlockAtMs
        if (!bypassCache && lastAt >= 0L && now >= lastAt && now - lastAt < OVERRIDE_CACHE_TTL_MS) {
            return cachedTempUnlocked
        }
        val unlocked = try {
            val raw = bridge.localApi("GET", "/api/learning/state", "", asParent = false, bypassIntercept = true)
            val env = JSONObject(raw)
            if (env.optInt("status", 0) !in 200..299) {
                false
            } else {
                val body = JSONObject(env.optString("body"))
                val mode = body.optJSONObject("learning")?.optJSONObject("override")?.optString("mode").orEmpty()
                mode == "unlock" || mode == "indefinite"
            }
        } catch (_: Throwable) {
            false
        }
        cachedTempUnlocked = unlocked
        cachedTempUnlockAtMs = if (bypassCache) -1L else now
        return unlocked
    }

    /**
     * 旧底座（v0.7.3–v0.7.7）在 shouldKeepStickyUsage 返回 false 后仍会跌落到 pickRecentUsage
     * 把刚退后台的白名单应用捞回来；记录连续收到 paused && whitelisted 的时长，供 evaluateTick 在 2.5 秒防抖后拦截复活。
     */
    internal fun isStickyWhitelistPausedConfirmed(nowElapsedMs: Long = RuntimeWhitelistVerifier.elapsedMsProvider()): Boolean {
        val since = pausedStickyWhitelistSinceMs
        val last = pausedStickyWhitelistLastSeenMs
        if (since <= 0L || last <= 0L) return false
        if (nowElapsedMs < last || nowElapsedMs - last > STICKY_PAUSED_FRESH_WINDOW_MS) {
            pausedStickyWhitelistSinceMs = 0L
            pausedStickyWhitelistLastSeenMs = 0L
            return false
        }
        return nowElapsedMs >= since && nowElapsedMs - since >= RuntimeWhitelistVerifier.PAUSED_GRACE_MS
    }

    override fun shouldKeepStickyUsage(
        isFresh: Boolean,
        paused: Boolean,
        playbackActive: Boolean,
        whitelisted: Boolean,
        isSettingsPkg: Boolean
    ): Boolean {
        val now = RuntimeWhitelistVerifier.elapsedMsProvider()
        if (paused) {
            if (whitelisted) {
                val prevLast = pausedStickyWhitelistLastSeenMs
                if (pausedStickyWhitelistSinceMs <= 0L || now < prevLast || now - prevLast > STICKY_PAUSED_FRESH_WINDOW_MS) {
                    pausedStickyWhitelistSinceMs = now.coerceAtLeast(1L)
                }
                pausedStickyWhitelistLastSeenMs = now.coerceAtLeast(1L)
            } else {
                pausedStickyWhitelistSinceMs = 0L
                pausedStickyWhitelistLastSeenMs = 0L
            }
            return false
        }
        pausedStickyWhitelistSinceMs = 0L
        pausedStickyWhitelistLastSeenMs = 0L
        if (isFresh) return true
        if (whitelisted) return true
        return playbackActive && !isSettingsPkg
    }

    override fun shouldClearTamper(
        flaggedAt: Long,
        pkg: String?,
        selfPackage: String?,
        isTransient: Boolean,
        isSettingsPkg: Boolean,
        now: Long
    ): Boolean {
        if (flaggedAt <= 0L) return false
        val elapsed = now - flaggedAt
        if (pkg.isNullOrEmpty()) return elapsed >= TAMPER_MAX_DURATION_MS
        if (elapsed < TAMPER_CLEAR_GUARD_MS) return false
        if (pkg == selfPackage || isTransient) return false
        if (pkg.contains("packageinstaller", ignoreCase = true) || isSettingsPkg) return false
        // 悬浮密码锁不改变底层 Activity 包名：桌面卸载弹窗（如 DeleteDialog / DelManagerActivity）未切回普通桌面时不得自动清锁
        if (RuntimeAccessibilityPolicy.isPotentialUninstallWindow(pkg, observedClassProvider(pkg))) return false
        return true
    }

    override fun isAppBlocked(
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
    ): Boolean {
        val baseBypassed = !supervisionEnabled || unlimited || inExemptWindow ||
            pkg.isNullOrEmpty() || pkg == ownPackage || isSystemExempt || pkg in watchWhitelist
        if (baseBypassed) {
            RuntimeAppDailyLimits.noteAccessDecision(pkg, true)
            RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = false, byDailyLimit = false)
            return false
        }
        val bridge = bridgeProvider()
        val now = RuntimeAppDailyLimits.elapsedMsProvider()
        val effectiveRecentlyVerified = recentlyVerified && now >= suppressRecentlyVerifiedUntilMs
        val blockedByList = !effectiveRecentlyVerified && when (mode.trim()) {
            MODE_BLACKLIST -> pkg in restrictedApps
            MODE_ALLOWLIST -> restrictedApps.isNotEmpty() && hasLauncherActivity && pkg !in restrictedApps
            else -> false
        }
        val hasDailyLimit = RuntimeAppDailyLimits.limitsOf(bridge).containsKey(pkg)
        // 家长通过电视「家长验证解锁」或手机端「临时解锁」放行期间，应同时放行黑白名单与单应用每日限时且不扣孩子单应用额度；
        // 仅在本机刚验密进设置的 2 分钟宽限（recentlyVerified）内，仍按原约定对单应用每日限时照常计时生效。
        if ((blockedByList || hasDailyLimit) && isParentTempUnlocked(bridge)) {
            RuntimeAppDailyLimits.noteAccessDecision(pkg, true)
            RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = false, byDailyLimit = false)
            return false
        }
        RuntimeAppDailyLimits.noteAccessDecision(pkg, false)
        if (blockedByList) {
            RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = true, byDailyLimit = false)
            return true
        }
        val blockedByLimit = hasDailyLimit && RuntimeAppDailyLimits.isLimitReached(bridge, pkg)
        RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = blockedByLimit, byDailyLimit = blockedByLimit)
        return blockedByLimit
    }
}
