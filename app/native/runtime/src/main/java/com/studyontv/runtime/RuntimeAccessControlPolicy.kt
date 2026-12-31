package com.studyontv.runtime

import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.HostBridge
import java.util.Locale

/**
 * 厂商安全中心列表、系统临时浮窗识别、防卸载清理与黑白名单规则，随 runtime-v* 热更生效。
 */
internal class RuntimeAccessControlPolicy(
    private val bridgeProvider: () -> HostBridge? = { null }
) : AccessControlPolicy {

    companion object {
        private const val MODE_BLACKLIST = "blacklist"
        private const val MODE_ALLOWLIST = "allowlist"
        private const val TAMPER_CLEAR_GUARD_MS = 1_500L
        private const val TAMPER_MAX_DURATION_MS = 60_000L
        private const val STICKY_PAUSED_FRESH_WINDOW_MS = 3_500L

        private val CORE_SETTINGS = setOf(
            "com.android.settings",
            "com.android.tv.settings",
            "com.google.android.tv.settings",
            "com.samsung.accessibility"
        )

        private val VENDOR_SECURITY_CENTERS = setOf(
            "com.miui.securitycenter",
            "com.miui.guardprovider",
            "com.coloros.safecenter",
            "com.oplus.safecenter",
            "com.oplus.appdetail",
            "com.vivo.permissionmanager",
            "com.iqoo.secure",
            "com.huawei.systemmanager",
            "com.hihonor.systemmanager",
            "com.zui.safecenter"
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

    internal fun resetStickyState() {
        pausedStickyWhitelistSinceMs = 0L
        pausedStickyWhitelistLastSeenMs = 0L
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
        // 家长刚在本机验证完密码设置 1 分钟测试限时时，应用每日限时必须立刻开始计时和生效，不受 2 分钟验密宽限跳过
        RuntimeAppDailyLimits.noteAccessDecision(pkg, baseBypassed)
        if (baseBypassed) {
            RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = false, byDailyLimit = false)
            return false
        }
        if (!recentlyVerified) {
            val blockedByList = when (mode.trim()) {
                MODE_BLACKLIST -> pkg in restrictedApps
                MODE_ALLOWLIST -> restrictedApps.isNotEmpty() && hasLauncherActivity && pkg !in restrictedApps
                else -> false
            }
            if (blockedByList) {
                RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = true, byDailyLimit = false)
                return true
            }
        }
        val blockedByLimit = RuntimeAppDailyLimits.isLimitReached(bridgeProvider(), pkg)
        RuntimeAppDailyLimits.noteBlockedResult(pkg, blocked = blockedByLimit, byDailyLimit = blockedByLimit)
        return blockedByLimit
    }
}
