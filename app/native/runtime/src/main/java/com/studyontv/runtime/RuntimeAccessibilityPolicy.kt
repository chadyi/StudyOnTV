package com.studyontv.runtime

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.studyontv.host.A11yAction
import com.studyontv.host.A11yWindowEvent
import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.AccessibilityPolicy
import com.studyontv.host.HostBridge
import com.studyontv.host.WindowInfo
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 无障碍事件过滤、自卸载识别、海信按键策略与画中画浮窗判定，随 runtime-v* 热更生效。
 */
internal class RuntimeAccessibilityPolicy(
    private val accessControl: AccessControlPolicy,
    private val bridgeProvider: () -> HostBridge? = { null },
    private val overlayEventVerifier: (String, String?) -> Boolean = { _, _ -> false },
    private val activeWindowTextsProvider: () -> List<String> = { collectActiveWindowTextsFromKernel() }
) : AccessibilityPolicy {

    companion object {
        private const val WINDOW_TYPE_APPLICATION = 1
        private const val WINDOWS_CHANGED_MIN_INTERVAL_MS = 350L
        private const val WHITELIST_CACHE_MS = 2_000L
        private val DEFAULT_SELF_LABELS = setOf("题了个题", "StudyOnTV")

        internal fun isPotentialUninstallWindow(pkg: String?, className: String?): Boolean {
            if (pkg.isNullOrEmpty()) return false
            if (pkg.contains("packageinstaller", ignoreCase = true)) return true
            val cls = className.orEmpty()
            return cls.contains("uninstall", ignoreCase = true) ||
                cls.contains("deletedialog", ignoreCase = true) ||
                cls.contains("delmanager", ignoreCase = true)
        }

        /** 兼容旧底座未对桌面卸载弹窗（如小米 com.miui.home.launcher.uninstall.DeleteDialog）采集文本的场景。 */
        @Suppress("DEPRECATION")
        private fun collectActiveWindowTextsFromKernel(): List<String> {
            val root = try { RuntimeOsController.currentKernel()?.activeAccessibilityService()?.rootInActiveWindow } catch (_: Throwable) { null }
                ?: return emptyList()
            val out = ArrayList<String>(24)
            val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
            queue.addLast(root to 0)
            var visited = 0
            while (queue.isNotEmpty() && visited < 32) {
                val (node, depth) = queue.removeFirst()
                visited++
                try {
                    node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
                    node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
                    if (depth < 6 && visited < 32) {
                        val count = try { node.childCount } catch (_: Exception) { 0 }
                        for (i in 0 until count) {
                            if (visited + queue.size >= 32) break
                            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
                            queue.addLast(child to (depth + 1))
                        }
                    }
                } finally {
                    if (Build.VERSION.SDK_INT < 34) {
                        try { node.recycle() } catch (_: Exception) { }
                    }
                }
            }
            while (queue.isNotEmpty()) {
                val (node, _) = queue.removeFirst()
                if (Build.VERSION.SDK_INT < 34) {
                    try { node.recycle() } catch (_: Exception) { }
                }
            }
            return out
        }
    }

    @Volatile private var lastAcceptedPkg: String? = null
    @Volatile private var lastObservedPkg: String? = null
    @Volatile private var lastObservedClass: String? = null
    private val lastClassByPkg = ConcurrentHashMap<String, String>()
    @Volatile private var cachedWhitelist: Set<String> = emptySet()
    @Volatile private var cachedWhitelistAtMs: Long = 0L

    internal fun resetState() {
        lastAcceptedPkg = null
        lastObservedPkg = null
        lastObservedClass = null
        lastClassByPkg.clear()
        cachedWhitelist = emptySet()
        cachedWhitelistAtMs = 0L
    }

    internal fun observedClassFor(pkg: String?): String? {
        if (pkg.isNullOrEmpty()) return null
        if (pkg == lastObservedPkg && !lastObservedClass.isNullOrBlank()) return lastObservedClass
        return lastClassByPkg[pkg]
    }

    private fun currentWhitelist(nowElapsedMs: Long): Set<String> {
        val bridge = bridgeProvider() ?: return emptySet()
        if (cachedWhitelistAtMs > 0L && nowElapsedMs >= cachedWhitelistAtMs && nowElapsedMs - cachedWhitelistAtMs < WHITELIST_CACHE_MS) {
            return cachedWhitelist
        }
        val parsed = RuntimeWhitelistVerifier.parseWatchWhitelist(bridge.configJson())
        cachedWhitelist = parsed
        cachedWhitelistAtMs = nowElapsedMs.coerceAtLeast(1L)
        return parsed
    }

    override fun decideWindowEvent(event: A11yWindowEvent): A11yAction {
        if (event.isWindowsChanged) {
            val shouldCheck = !event.isTv &&
                event.hasLearningActivity &&
                event.nowElapsedMs - event.lastWindowsCheckAt >= WINDOWS_CHANGED_MIN_INTERVAL_MS
            return if (shouldCheck) A11yAction.CHECK_FLOATING else A11yAction.IGNORE
        }
        if (!event.isWindowStateChanged) return A11yAction.IGNORE
        val pkg = event.pkg
        if (pkg != null && event.isInputMethod) return A11yAction.IGNORE
        if (isPotentialUninstallWindow(pkg, event.className)) {
            val effectiveTexts = if (event.texts.isNotEmpty()) event.texts else activeWindowTextsProvider()
            if (isSelfUninstallPrompt(event.className.orEmpty(), effectiveTexts, event.selfLabels)) {
                val cls = event.className?.trim().orEmpty()
                if (!pkg.isNullOrEmpty() && cls.isNotEmpty()) {
                    lastObservedPkg = pkg
                    lastObservedClass = cls
                    lastClassByPkg[pkg] = cls
                }
                return A11yAction.TRIGGER_TAMPER_BACK
            }
        }
        val isVendorSec = accessControl.isVendorSecurityCenter(pkg)
        if (shouldIgnoreOverlayWindow(pkg, event.className, isVendorSec)) return A11yAction.IGNORE
        val ownOverlay = pkg == event.selfPackage && !event.hasResumedActivity
        if (ownOverlay) return A11yAction.IGNORE
        if (pkg != null && pkg != event.selfPackage) {
            // 白名单应用转到后台后若刷新裸 View/Layout 悬浮窗，禁止其劫持前台包名（真正切回前台时会收到 Activity 事件）
            val last = lastAcceptedPkg
            if (last != null && last != pkg &&
                RuntimeWhitelistVerifier.isBareViewClass(event.className) &&
                pkg in currentWhitelist(event.nowElapsedMs)
            ) {
                return A11yAction.IGNORE
            }
            if (overlayEventVerifier(pkg, event.className)) {
                return A11yAction.IGNORE
            }
            if (!accessControl.isTransientPackage(pkg)) {
                lastAcceptedPkg = pkg
                val cls = event.className?.trim().orEmpty()
                if (pkg != lastObservedPkg) {
                    lastObservedPkg = pkg
                    lastObservedClass = cls.ifEmpty { null }
                } else if (cls.isNotEmpty()) {
                    lastObservedClass = cls
                }
                if (cls.isNotEmpty()) lastClassByPkg[pkg] = cls
            }
        }
        return A11yAction.UPDATE_FOREGROUND
    }

    override fun shouldIgnoreOverlayWindow(
        pkg: String?,
        className: String?,
        isVendorSecurityCenter: Boolean
    ): Boolean {
        if (pkg.isNullOrEmpty()) return true
        val cls = className.orEmpty()
        if (accessControl.isTransientClassName(cls)) return true
        if (cls.startsWith("android.inputmethodservice.") ||
            cls.endsWith("Toast", ignoreCase = true) ||
            cls.contains("PopupWindow", ignoreCase = true) ||
            cls.contains("PopupDecorView", ignoreCase = true)
        ) {
            return true
        }
        if (isVendorSecurityCenter) {
            if (cls.isBlank()) return true
            if (cls.startsWith("android.widget.") || cls.startsWith("android.view.")) return true
            val isRealPage = cls.contains("Activity", ignoreCase = true) ||
                cls.contains("Dialog", ignoreCase = true)
            if (!isRealPage) return true
        }
        return false
    }

    override fun isSelfUninstallPrompt(
        className: String,
        texts: Collection<String>,
        selfLabels: Set<String>
    ): Boolean {
        val effectiveLabels = buildSet {
            addAll(DEFAULT_SELF_LABELS)
            selfLabels.forEach { if (it.isNotBlank()) add(it.trim()) }
        }
        val mentionsSelf = texts.any { t ->
            effectiveLabels.any { label -> t.contains(label, ignoreCase = true) }
        }
        if (!mentionsSelf) return false
        return className.contains("Uninstall", ignoreCase = true) ||
            className.contains("Delete", ignoreCase = true) ||
            texts.any { it.contains("卸载") || it.contains("uninstall", ignoreCase = true) }
    }

    override fun isHisenseVendor(manufacturer: String, brand: String, model: String): Boolean {
        val combined = "$manufacturer $brand $model".lowercase(Locale.US)
        return "hisense" in combined || "vidaa" in combined || "vidda" in combined || "jamdeo" in combined
    }

    override fun shouldRequestKeyFilter(
        shouldBlockHome: Boolean,
        manufacturer: String,
        brand: String,
        model: String
    ): Boolean = shouldBlockHome && !isHisenseVendor(manufacturer, brand, model)

    override fun findFloatingExternalPackage(
        windows: List<WindowInfo>,
        anchorPackage: String,
        selfPackage: String,
        isExcluded: (String) -> Boolean
    ): String? {
        val anchorLayer = windows
            .filter { it.windowType == WINDOW_TYPE_APPLICATION && it.pkg == anchorPackage && it.width > 0 && it.height > 0 }
            .maxOfOrNull { it.layer }
        return windows
            .filter { win ->
                val pkg = win.pkg
                win.windowType == WINDOW_TYPE_APPLICATION &&
                    win.width > 0 && win.height > 0 &&
                    !pkg.isNullOrEmpty() &&
                    pkg != selfPackage &&
                    pkg != anchorPackage &&
                    !isExcluded(pkg) &&
                    (win.inPictureInPicture || (anchorLayer != null && win.layer > anchorLayer))
            }
            .maxByOrNull { it.layer }
            ?.pkg
    }

    override fun isAcceptableActiveWindow(
        pkg: String?,
        selfPackage: String,
        isTransient: Boolean,
        isInputMethod: Boolean,
        isVendorSecurityCenter: Boolean,
        windowType: Int?
    ): Boolean {
        if (pkg.isNullOrEmpty() || pkg == selfPackage || isTransient || isInputMethod) return false
        if (windowType != null && windowType != WINDOW_TYPE_APPLICATION) return false
        if (isVendorSecurityCenter && windowType != WINDOW_TYPE_APPLICATION) return false
        return true
    }
}
