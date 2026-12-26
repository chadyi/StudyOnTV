package com.studyontv.runtime

import org.json.JSONObject
import java.util.Locale

/**
 * 不计时白名单应用的前台真值核验与后台浮窗防劫持：
 * - 纯状态机与窗口几何判定无 Android SDK 依赖，可直接由 JVM 单测验证；
 * - 避免白名单应用退到后台后因 UsageStats 粘性缓存、pickRecentUsage 复活或后台悬浮窗刷新导致永久停计时。
 */
object RuntimeWhitelistVerifier {
    const val PAUSED_GRACE_MS = 2_500L
    const val WINDOW_TYPE_APPLICATION = 1

    /** 允许单测注入单调时钟；生产环境使用 Android SystemClock.elapsedRealtime。 */
    var elapsedMsProvider: () -> Long = {
        try { android.os.SystemClock.elapsedRealtime() } catch (_: Throwable) { System.currentTimeMillis() }
    }

    enum class StaleReason(val code: String) {
        NONE("none"),
        ACTIVE_WINDOW_OTHER_APP("active_window_other_app"),
        ACTIVE_LAUNCHER_PLAYING("active_launcher_playing"),
        WHITELIST_ABSENT_FROM_WINDOWS("whitelist_absent_from_windows"),
        COEXISTING_UNEXEMPT_WINDOW("coexisting_unexempt_window"),
        USAGE_PAUSED_CONFIRMED("usage_paused_confirmed"),
        USAGE_OTHER_APP_ACTIVE("usage_other_app_active"),
        USAGE_LAUNCHER_PLAYING("usage_launcher_playing"),
        STICKY_PAUSED_HOST_FALLBACK("sticky_paused_host_fallback")
    }

    data class VisibleWindow(
        val pkg: String?,
        val windowType: Int,
        val layer: Int,
        val inPictureInPicture: Boolean,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)

        fun covers(other: VisibleWindow): Boolean =
            left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
    }

    enum class UsageEventKind {
        RESUMED,
        PAUSED,
        STOPPED
    }

    data class UsageTrackerState(
        val pkg: String?,
        val className: String?,
        val paused: Boolean,
        val pausedAtElapsedMs: Long
    )

    private val KNOWN_LAUNCHERS = setOf(
        "com.android.tv.launcher", "com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx",
        "com.android.launcher", "com.android.launcher3", "com.tcl.launcher", "com.tcl.tv.launcher", "com.mitv.tvhome",
        "com.hisense.tv.launcher", "com.google.android.apps.nexuslauncher", "com.miui.home",
        "com.sec.android.app.launcher", "com.huawei.android.launcher", "com.oppo.launcher", "com.vivo.launcher",
        "com.skyworth.launcher", "com.coocaa.launcher", "com.changhong.launcher", "com.philips.launcher",
        "com.sony.dtv.launcher", "com.mediatek.launcher", "com.amlogic.launcher", "com.dangbei.launcher",
        "com.hisense.vidaa.launcher", "com.tcl.tv.launcherx", "com.ktc.launcher", "com.haier.launcher",
        "com.tcl.cyberui", "com.jamdeo.tv.vod", "com.huawei.homevision.launcher"
    )

    private val DIALER_PACKAGES = setOf(
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.emergency"
    )

    fun isKnownLauncher(pkg: String?, resolvedLauncher: String? = null): Boolean {
        if (pkg.isNullOrEmpty()) return false
        if (!resolvedLauncher.isNullOrEmpty() && pkg == resolvedLauncher) return true
        return pkg in KNOWN_LAUNCHERS
    }

    fun isDialerPackage(pkg: String?): Boolean = pkg != null && pkg in DIALER_PACKAGES

    fun isInputMethodName(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        val lower = pkg.lowercase(Locale.US)
        return lower.contains("inputmethod") || lower.contains("keyboard") || lower.contains("secime") || lower.contains("input_")
    }

    /** 仅 View / Layout 基类而非 Activity 或 Dialog，用于识别后台应用的悬浮视图刷新。 */
    fun isBareViewClass(className: String?): Boolean {
        if (className.isNullOrBlank()) return false
        return className.startsWith("android.widget.") || className.startsWith("android.view.")
    }

    fun parseWatchWhitelist(configJson: String): Set<String> {
        if (configJson.isBlank()) return emptySet()
        return try {
            val arr = JSONObject(configJson).optJSONArray("watchWhitelist") ?: return emptySet()
            val out = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { out.add(it) }
            }
            out
        } catch (_: Throwable) {
            emptySet()
        }
    }

    /**
     * 基于无障碍实时焦点窗口与可见应用窗口列表，核验宿主上报的白名单前台是否真实有效。
     * - 焦点已切到非豁免应用或 TV 桌面正在播放音视频时，立即判为失效；
     * - 屏幕可见应用窗口列表中已完全不存在白名单应用而存在其他应用时，判为失效；
     * - 白名单应用可见但同屏叠加画中画、顶层悬浮窗或分屏未豁免视频应用时，判为失效；
     * - 仅停留在无播放的桌面时不误计观看时长。
     */
    fun evaluateVisibleWindows(
        whitelistedPkg: String,
        isTv: Boolean,
        whitelist: Set<String>,
        activeWindowPkg: String?,
        activeWindowType: Int?,
        windows: List<VisibleWindow>,
        isExcluded: (String) -> Boolean,
        isLauncher: (String) -> Boolean,
        audioPlaying: Boolean
    ): StaleReason {
        if (!activeWindowPkg.isNullOrEmpty() &&
            (activeWindowType == null || activeWindowType == WINDOW_TYPE_APPLICATION) &&
            !isExcluded(activeWindowPkg)
        ) {
            if (activeWindowPkg != whitelistedPkg && activeWindowPkg !in whitelist) {
                if (isLauncher(activeWindowPkg)) {
                    if (isTv && audioPlaying) return StaleReason.ACTIVE_LAUNCHER_PLAYING
                } else {
                    return StaleReason.ACTIVE_WINDOW_OTHER_APP
                }
            }
        }

        val appWindows = windows.filter {
            it.windowType == WINDOW_TYPE_APPLICATION && it.width > 0 && it.height > 0 && !it.pkg.isNullOrEmpty()
        }
        if (appWindows.isEmpty()) return StaleReason.NONE

        val whitelistWindows = appWindows.filter {
            val p = it.pkg!!
            p == whitelistedPkg || p in whitelist
        }
        val unexemptApps = appWindows.filter {
            val p = it.pkg!!
            p != whitelistedPkg && p !in whitelist && !isExcluded(p) && !isLauncher(p)
        }
        val visibleLaunchers = appWindows.filter {
            val p = it.pkg!!
            p != whitelistedPkg && p !in whitelist && isLauncher(p)
        }

        if (whitelistWindows.isEmpty()) {
            if (unexemptApps.isNotEmpty()) return StaleReason.WHITELIST_ABSENT_FROM_WINDOWS
            if (isTv && audioPlaying && visibleLaunchers.isNotEmpty()) return StaleReason.ACTIVE_LAUNCHER_PLAYING
            return StaleReason.NONE
        }

        if (unexemptApps.isNotEmpty()) {
            val exposed = unexemptApps.any { other ->
                if (other.inPictureInPicture) return@any true
                val occluded = whitelistWindows.any { wl -> wl.layer > other.layer && wl.covers(other) }
                !occluded
            }
            if (exposed) return StaleReason.COEXISTING_UNEXEMPT_WINDOW
        }
        return StaleReason.NONE
    }

    /**
     * 判断一条无障碍 TYPE_WINDOW_STATE_CHANGED 事件是否来自后台应用的非应用级悬浮窗口：
     * - 若当前可见应用窗口列表中该包完全没有 TYPE_APPLICATION 窗口而另有正常应用在前台，必为后台悬浮窗；
     * - 若类名为裸 android.widget.* / android.view.* 且当前焦点应用属于其他正常应用，同样判定为后台浮窗。
     */
    fun isNonApplicationOverlayEvent(
        pkg: String,
        className: String?,
        activeWindowPkg: String?,
        activeWindowType: Int?,
        windows: List<VisibleWindow>,
        isExcluded: (String) -> Boolean
    ): Boolean {
        val appWindows = windows.filter {
            it.windowType == WINDOW_TYPE_APPLICATION && it.width > 0 && it.height > 0 && !it.pkg.isNullOrEmpty()
        }
        if (appWindows.isNotEmpty()) {
            val pkgHasAppWindow = appWindows.any { it.pkg == pkg }
            val otherAppVisible = appWindows.any { val p = it.pkg!!; p != pkg && !isExcluded(p) }
            if (!pkgHasAppWindow && otherAppVisible) return true
        }
        if (isBareViewClass(className) &&
            !activeWindowPkg.isNullOrEmpty() &&
            activeWindowPkg != pkg &&
            (activeWindowType == null || activeWindowType == WINDOW_TYPE_APPLICATION) &&
            !isExcluded(activeWindowPkg)
        ) {
            return true
        }
        return false
    }

    /**
     * 独立的 UsageEvents 状态机：精确按 `(pkg, className)` 追踪 RESUMED / PAUSED / STOPPED，
     * 防止同包 ActivityA -> ActivityB 切换时的延迟 STOPPED(A) 误标退后台，同时杜绝 pickRecentUsage 复活已退后台白名单。
     */
    class UsageEventTracker {
        private var currentPkg: String? = null
        private var currentClass: String? = null
        private var paused: Boolean = false
        private var pausedAtElapsedMs: Long = 0L
        private var lastEventWallMs: Long = 0L

        @Synchronized
        fun reset() {
            currentPkg = null
            currentClass = null
            paused = false
            pausedAtElapsedMs = 0L
            lastEventWallMs = 0L
        }

        @Synchronized
        fun onWallClockJumpBack() {
            lastEventWallMs = 0L
        }

        @Synchronized
        fun onEvent(
            pkg: String?,
            className: String?,
            kind: UsageEventKind,
            eventWallMs: Long,
            eventElapsedMs: Long,
            isIgnored: (String, String?) -> Boolean
        ) {
            if (eventWallMs > 0L && eventWallMs < lastEventWallMs) return
            if (eventWallMs > lastEventWallMs) lastEventWallMs = eventWallMs
            if (pkg.isNullOrEmpty() || isIgnored(pkg, className)) return
            when (kind) {
                UsageEventKind.RESUMED -> {
                    currentPkg = pkg
                    currentClass = className
                    paused = false
                    pausedAtElapsedMs = 0L
                }
                UsageEventKind.PAUSED -> {
                    if (currentPkg == null) {
                        currentPkg = pkg
                        currentClass = className
                        paused = true
                        pausedAtElapsedMs = eventElapsedMs.coerceAtLeast(1L)
                    } else {
                        val matchesActivity = className.isNullOrEmpty() || currentClass.isNullOrEmpty() || className == currentClass
                        if (pkg == currentPkg && matchesActivity) {
                            if (!paused) pausedAtElapsedMs = eventElapsedMs.coerceAtLeast(1L)
                            paused = true
                        }
                    }
                }
                UsageEventKind.STOPPED -> {
                    // 仅精确匹配当前前台 Activity 类名才置 paused，避免同应用内 A -> B 切换后延迟到达的 STOPPED(A) 误判
                    if (pkg == currentPkg && !className.isNullOrEmpty() && !currentClass.isNullOrEmpty() && className == currentClass) {
                        if (!paused) pausedAtElapsedMs = eventElapsedMs.coerceAtLeast(1L)
                        paused = true
                    }
                }
            }
        }

        @Synchronized
        fun snapshot(): UsageTrackerState = UsageTrackerState(currentPkg, currentClass, paused, pausedAtElapsedMs)

        fun evaluate(
            whitelistedPkg: String,
            isTv: Boolean,
            whitelist: Set<String>,
            nowElapsedMs: Long,
            isExcluded: (String) -> Boolean,
            isLauncher: (String) -> Boolean,
            audioPlaying: Boolean
        ): StaleReason {
            val st = snapshot()
            val cur = st.pkg ?: return StaleReason.NONE
            if (cur == whitelistedPkg) {
                val confirmedPaused = st.paused && st.pausedAtElapsedMs > 0L &&
                    (nowElapsedMs < st.pausedAtElapsedMs || nowElapsedMs - st.pausedAtElapsedMs >= PAUSED_GRACE_MS)
                return if (confirmedPaused) StaleReason.USAGE_PAUSED_CONFIRMED else StaleReason.NONE
            }
            if (st.paused) {
                // 最近一次活跃的是桌面且也已退后台（切信号源/HDMI/直播），原白名单同样不可能在前台
                if (isLauncher(cur) && st.pausedAtElapsedMs > 0L &&
                    (nowElapsedMs < st.pausedAtElapsedMs || nowElapsedMs - st.pausedAtElapsedMs >= PAUSED_GRACE_MS)
                ) {
                    return StaleReason.USAGE_PAUSED_CONFIRMED
                }
                return StaleReason.NONE
            }
            if (cur in whitelist || isExcluded(cur)) return StaleReason.NONE
            if (isLauncher(cur)) {
                return if (isTv && audioPlaying) StaleReason.USAGE_LAUNCHER_PLAYING else StaleReason.NONE
            }
            return StaleReason.USAGE_OTHER_APP_ACTIVE
        }
    }
}
