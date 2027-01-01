package com.studyontv.runtime

import java.util.Locale

/**
 * 识别电视/平板的假待机黑屏、关机广告与息屏时钟（AOD）前台：
 * 创维 / 酷开等电视按遥控器电源键后会停留在 `com.tianci.system / WakeLockActivity`（或
 * `TrueStandbyLockActivity`、`STRLockActivity`、`com.tianci.ad / PowerOffActivity`），
 * 期间系统仍上报 `PowerManager.isInteractive=true` 与 `Display.STATE_ON`，
 * 若不单独识别会把孩子的可使用时长在黑屏待机期间扣光（#255）。
 */
object RuntimeStandbyGuard {
    private val EXPLICIT_STANDBY_PACKAGES = setOf(
        "com.miui.aod",
        "com.huawei.aod",
        "com.hihonor.aod",
        "com.samsung.android.app.aodservice",
        "com.oplus.aod",
        "com.vivo.aod",
        "com.tcl.shutdowndialog"
    )

    private val STANDBY_SIMPLE_CLASSES = setOf(
        "wakelockactivity",
        "truestandbylockactivity",
        "strlockactivity",
        "poweroffactivity",
        "shutdownactivity",
        "shutdowndialog",
        "standbyactivity",
        "fakestandbyactivity",
        "standbylockactivity",
        "standbyscreenactivity",
        "screenoffactivity",
        "screenofflockactivity",
        "blackscreenactivity",
        "aodactivity"
    )

    private val TIANCI_AD_STANDBY_CLASSES = setOf(
        "poweroffactivity",
        "bootviewactivity",
        "screensaveractivity"
    )

    private val TV_SCREENSAVER_PACKAGES = setOf(
        "com.mitv.screensaver",
        "com.xiaomi.mitv.hyper.screensaver",
        "com.coocaa.screensaver"
    )

    private fun simpleClassLower(className: String?): String {
        if (className.isNullOrBlank()) return ""
        return className.substringAfterLast('.').substringBefore('$').trim().lowercase(Locale.US)
    }

    private fun isTvScreensaverClass(className: String?): Boolean {
        val simple = simpleClassLower(className)
        return simple.contains("screensaver") && simple.endsWith("activity")
    }

    fun isExplicitStandbyClass(className: String?): Boolean =
        simpleClassLower(className) in STANDBY_SIMPLE_CLASSES

    fun isAlwaysStandbyPackage(pkg: String?): Boolean =
        !pkg.isNullOrBlank() && pkg in EXPLICIT_STANDBY_PACKAGES

    /** 仅当当前包名需要结合音频播放状态区分假待机或屏保时才触发 AudioManager 查询，避免常规视频 tick 多余 IPC。 */
    fun needsAudioCheck(pkg: String?, className: String?, isTv: Boolean): Boolean {
        if (!isTv || pkg.isNullOrBlank()) return false
        if (pkg in EXPLICIT_STANDBY_PACKAGES || isExplicitStandbyClass(className)) return false
        return pkg == "com.tianci.system" ||
            pkg == "com.tianci.ad" ||
            pkg in TV_SCREENSAVER_PACKAGES ||
            isTvScreensaverClass(className)
    }

    fun isStandbyForeground(
        pkg: String?,
        className: String?,
        isTv: Boolean,
        audioActive: Boolean
    ): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg in EXPLICIT_STANDBY_PACKAGES) return true
        if (isExplicitStandbyClass(className)) return true
        if (!isTv) return false
        if (pkg in TV_SCREENSAVER_PACKAGES || isTvScreensaverClass(className)) {
            return !audioActive
        }
        if (pkg == "com.tianci.system") {
            return !audioActive
        }
        if (pkg == "com.tianci.ad") {
            val simple = simpleClassLower(className)
            if (simple in TIANCI_AD_STANDBY_CLASSES) return true
            return (className.isNullOrBlank() || RuntimeWhitelistVerifier.isBareViewClass(className)) && !audioActive
        }
        return false
    }
}
