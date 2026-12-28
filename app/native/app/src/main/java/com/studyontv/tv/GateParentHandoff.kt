package com.studyontv.tv

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.view.KeyEvent
import android.webkit.WebView

/**
 * 锁屏悬浮层切入家长管理页的交接协调器：
 * 1. 先给门卫设置短暂宽限期并保持悬浮窗可见，再拉起 ParentActivity，避免先拆窗暴露底层应用触发闪回或失去 Android 10+ 后台拉起豁免；
 * 2. 若国产 ROM 仍拦截后台拉起（1.2s 内 ParentActivity 未进入前台），直接在当前悬浮层内打开受密码保护的 /admin/ 页面兜底，杜绝外出无法解锁。
 */
internal class GateParentHandoff(
    private val context: Context,
    private val handler: Handler
) {
    @Volatile var inOverlayAdmin: Boolean = false
        private set

    private var pendingLaunchTask: Runnable? = null
    private var fallbackTask: Runnable? = null

    fun openParent(
        isAttached: () -> Boolean,
        goHome: (() -> Boolean)?,
        onHideGate: () -> Unit,
        onFallbackAdmin: () -> Unit
    ) {
        if (!isAttached() || inOverlayAdmin) return
        cancelPending()
        GateService.onOpeningParent(GateService.PARENT_LAUNCH_GRACE_MS)
        val exitSplit = Foreground.hasMultiWindowActivity() && goHome?.invoke() == true
        val launch = Runnable {
            pendingLaunchTask = null
            if (!isAttached() || inOverlayAdmin) return@Runnable
            val fallback = Runnable {
                fallbackTask = null
                val attachedNow = isAttached()
                if (!attachedNow || inOverlayAdmin) return@Runnable
                val parentResumed = Foreground.resumedActivity() is ParentActivity
                if (parentResumed) {
                    GateService.hideGates()
                    onHideGate()
                    return@Runnable
                }
                if (shouldFallbackToOverlayAdmin(attachedNow, parentResumed)) {
                    Diag.warn("Gate", "ParentActivity blocked or delayed, falling back to in-overlay /admin/")
                    onFallbackAdmin()
                }
            }
            fallbackTask = fallback
            handler.postDelayed(fallback, GateService.PARENT_FALLBACK_DELAY_MS)
            try {
                context.startActivity(
                    Intent(context, ParentActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                )
            } catch (e: Exception) {
                Diag.warn("Gate", "openParent startActivity failed: ${e.javaClass.simpleName}: ${e.message ?: ""}")
                cancelPending()
                if (isAttached() && !inOverlayAdmin) onFallbackAdmin()
            }
        }
        if (exitSplit) {
            pendingLaunchTask = launch
            handler.postDelayed(launch, 180L)
        } else {
            launch.run()
        }
    }

    fun enterAdmin(view: WebView): String {
        cancelPending()
        inOverlayAdmin = true
        val url = Prefs.localBase(context) + "admin/?overlay_fallback=1"
        view.loadUrl(url)
        view.requestFocus()
        return url
    }

    fun exitAdmin(view: WebView, reason: String): String {
        inOverlayAdmin = false
        val url = Prefs.localBase(context) + "#/" + gateLearningPage(reason)
        view.loadUrl(url)
        view.evaluateJavascript("window.SOTV_RESUME&&SOTV_RESUME()", null)
        view.requestFocus()
        return url
    }

    fun handleKey(
        view: WebView,
        event: KeyEvent,
        onExitAdmin: () -> Unit,
        fallback: () -> Boolean
    ): Boolean = when (decideAdminKey(inOverlayAdmin, event.keyCode, event.action, event.repeatCount, view.canGoBack())) {
        AdminKeyAction.DELEGATE_LOCK -> fallback()
        AdminKeyAction.GO_BACK -> { view.goBack(); true }
        AdminKeyAction.EXIT_ADMIN -> { onExitAdmin(); true }
        AdminKeyAction.CONSUME -> true
        AdminKeyAction.PASS_TO_WEB -> false
    }

    fun cancelPending() {
        pendingLaunchTask?.let { handler.removeCallbacks(it) }
        pendingLaunchTask = null
        fallbackTask?.let { handler.removeCallbacks(it) }
        fallbackTask = null
    }

    fun reset() {
        cancelPending()
        inOverlayAdmin = false
    }

    internal enum class AdminKeyAction {
        DELEGATE_LOCK,
        GO_BACK,
        EXIT_ADMIN,
        CONSUME,
        PASS_TO_WEB
    }

    companion object {
        internal fun shouldFallbackToOverlayAdmin(overlayAttached: Boolean, parentResumed: Boolean): Boolean =
            overlayAttached && !parentResumed

        internal fun shouldDestroyOnHide(inOverlayAdmin: Boolean, lastErrorKind: String, pageReady: Boolean): Boolean =
            inOverlayAdmin || lastErrorKind == "page-blank" || lastErrorKind == "render-gone" || !pageReady

        internal fun decideAdminKey(
            inOverlayAdmin: Boolean,
            keyCode: Int,
            action: Int,
            repeatCount: Int,
            canGoBack: Boolean
        ): AdminKeyAction {
            if (!inOverlayAdmin) return AdminKeyAction.DELEGATE_LOCK
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                return if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
                    if (canGoBack) AdminKeyAction.GO_BACK else AdminKeyAction.EXIT_ADMIN
                } else {
                    AdminKeyAction.CONSUME
                }
            }
            return AdminKeyAction.PASS_TO_WEB
        }
    }
}
