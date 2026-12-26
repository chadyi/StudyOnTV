package com.studyontv.tv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import com.studyontv.host.WindowInfo

/** 无障碍可见窗口采样、非应用浮窗过滤与同屏/画中画几何判定，供 WatchAccessibilityService 委托调用。 */
internal object AccessibilityWindowProbe {
    const val WINDOW_TYPE_APPLICATION = 1

    /** 读取无障碍事件所属窗口类型：明确属于非应用级浮窗（如 TYPE_SYSTEM）时返回 true。 */
    @Suppress("DEPRECATION")
    fun isNonApplicationWindowEvent(event: AccessibilityEvent): Boolean {
        if (Build.VERSION.SDK_INT < 21) return false
        val source = try { event.source } catch (_: Throwable) { null } ?: return false
        var type: Int? = null
        try {
            val win = try { source.window } catch (_: Throwable) { null }
            if (win != null) {
                try {
                    type = win.type
                } finally {
                    if (Build.VERSION.SDK_INT < 34) {
                        try { win.recycle() } catch (_: Throwable) { }
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (Build.VERSION.SDK_INT < 34) {
                try { source.recycle() } catch (_: Throwable) { }
            }
        }
        return type != null && type != WINDOW_TYPE_APPLICATION
    }

    fun findFloatingExternalPackage(
        windows: List<WatchAccessibilityService.WindowSnapshot>,
        anchorPackage: String,
        selfPackage: String,
        isExcluded: (String) -> Boolean
    ): String? = RuntimeManager.withFallback {
        it.accessibility.findFloatingExternalPackage(
            windows = windows.map { w -> WindowInfo(w.pkg, w.windowType, w.layer, w.inPictureInPicture, w.width, w.height) },
            anchorPackage = anchorPackage,
            selfPackage = selfPackage,
            isExcluded = isExcluded
        )
    }

    fun findCoexistingExternalPackage(
        windows: List<WatchAccessibilityService.WindowSnapshot>,
        selfPackage: String,
        isExcluded: (String) -> Boolean
    ): String? = windows
        .filter { win ->
            val pkg = win.pkg
            win.windowType == WINDOW_TYPE_APPLICATION &&
                win.width > 0 && win.height > 0 &&
                !pkg.isNullOrEmpty() &&
                pkg != selfPackage &&
                !isExcluded(pkg)
        }
        .maxByOrNull { it.layer }
        ?.pkg

    /** 从同屏可见窗口快照中识别未被锚点窗口完全遮挡的外部应用（画中画 / 上层小窗 / 分屏并排）。 */
    fun findExposedExternalPackageOverAnchor(
        windows: List<WatchAccessibilityService.WindowSnapshot>,
        anchorPackage: String,
        selfPackage: String,
        isExcluded: (String) -> Boolean
    ): String? {
        val appWindows = windows.filter {
            it.windowType == WINDOW_TYPE_APPLICATION && it.width > 0 && it.height > 0 && !it.pkg.isNullOrEmpty()
        }
        val anchors = appWindows.filter { it.pkg == anchorPackage }
        return appWindows
            .filter { win ->
                val pkg = win.pkg!!
                pkg != selfPackage && pkg != anchorPackage && !isExcluded(pkg) && (
                    win.inPictureInPicture ||
                        anchors.isEmpty() ||
                        anchors.none { a -> a.layer > win.layer && a.covers(win) }
                    )
            }
            .maxByOrNull { it.layer }
            ?.pkg
    }

    @Suppress("DEPRECATION")
    fun collectApplicationWindows(svc: AccessibilityService): List<WatchAccessibilityService.WindowSnapshot> {
        val rawWindows = try { svc.windows } catch (_: Throwable) { null } ?: return emptyList()
        val snapshots = ArrayList<WatchAccessibilityService.WindowSnapshot>(rawWindows.size)
        val rect = Rect()
        for (win in rawWindows) {
            try {
                val type = win.type
                win.getBoundsInScreen(rect)
                val w = rect.width()
                val h = rect.height()
                if (type != WINDOW_TYPE_APPLICATION || w <= 0 || h <= 0) continue
                val root = try { win.root } catch (_: Exception) { null }
                val pkg = try {
                    root?.packageName?.toString()
                } finally {
                    if (root != null && Build.VERSION.SDK_INT < 34) {
                        try { root.recycle() } catch (_: Exception) { }
                    }
                }
                val inPip = if (Build.VERSION.SDK_INT >= 26) {
                    try { win.isInPictureInPictureMode } catch (_: Exception) { false }
                } else false
                snapshots.add(
                    WatchAccessibilityService.WindowSnapshot(
                        pkg, type, win.layer, inPip, w, h, rect.left, rect.top, rect.right, rect.bottom
                    )
                )
            } catch (_: Exception) {
            } finally {
                if (Build.VERSION.SDK_INT < 34) {
                    try { win.recycle() } catch (_: Exception) { }
                }
            }
        }
        return snapshots
    }

    fun visibleApplicationPackages(svc: AccessibilityService?): List<String> {
        if (svc == null || Build.VERSION.SDK_INT < 21) return emptyList()
        return collectApplicationWindows(svc)
            .sortedByDescending { it.layer }
            .mapNotNull { it.pkg?.takeIf { p -> p.isNotEmpty() } }
            .distinct()
    }

    @Suppress("DEPRECATION")
    fun activeWindowPackage(svc: AccessibilityService?, context: Context): String? {
        if (svc == null) return null
        val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return null
        var pkg: String? = null
        var windowType: Int? = null
        try {
            pkg = root.packageName?.toString()
            windowType = if (Build.VERSION.SDK_INT >= 21) {
                try {
                    val win = root.window
                    if (win != null) {
                        val type = win.type
                        if (Build.VERSION.SDK_INT < 34) {
                            try { win.recycle() } catch (_: Throwable) { }
                        }
                        type
                    } else null
                } catch (_: Throwable) { null }
            } else null
        } finally {
            if (Build.VERSION.SDK_INT < 34) {
                try { root.recycle() } catch (_: Exception) { }
            }
        }
        if (!WatchAccessibilityService.isAcceptableActiveWindow(
                pkg = pkg,
                selfPackage = context.packageName,
                isTransient = Foreground.isTransient(pkg),
                isInputMethod = Foreground.isInputMethod(context, pkg),
                isVendorSecurityCenter = SystemSettingsGuard.isVendorSecurityCenter(pkg),
                windowType = windowType
            )
        ) return null
        return pkg
    }
}
