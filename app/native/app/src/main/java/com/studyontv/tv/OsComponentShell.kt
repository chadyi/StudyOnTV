package com.studyontv.tv

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.studyontv.host.OsAccessibilityDelegate
import com.studyontv.host.OsActivityDelegate
import com.studyontv.host.OsJobDelegate
import com.studyontv.host.OsNotificationListenerDelegate
import com.studyontv.host.OsServiceDelegate

/**
 * Manifest 组件壳的统一防崩委托转发器：
 * 热更软件本体接管组件后若抛未捕获异常，自动记入防崩守卫并安全脱钩，不拖垮宿主壳子。
 */
internal class OsActivityShell(private val slot: String, private val activity: Activity) {
    private var delegate: OsActivityDelegate? = null
    val isActive: Boolean get() = delegate != null

    fun attach(savedInstanceState: Bundle?): Boolean {
        val created = OsDelegateRegistry.createActivity(slot, activity) ?: return false
        return try {
            created.onCreate(savedInstanceState)
            delegate = created
            true
        } catch (t: Throwable) {
            handleDelegateCrash("activity:$slot:onCreate", t)
            delegate = null
            false
        }
    }

    fun onStart() = guard("onStart") { it.onStart() }
    fun onResume() = guard("onResume") { it.onResume() }
    fun onPause() = guard("onPause") { it.onPause() }
    fun onStop() = guard("onStop") { it.onStop() }
    fun onNewIntent(intent: Intent?) = guard("onNewIntent") { it.onNewIntent(intent) }
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) =
        guard("onActivityResult") { it.onActivityResult(requestCode, resultCode, data) }
    fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) =
        guard("onRequestPermissionsResult") { it.onRequestPermissionsResult(requestCode, permissions, grantResults) }
    fun onMultiWindowModeChanged(inMultiWindow: Boolean) =
        guard("onMultiWindow") { it.onMultiWindowModeChanged(inMultiWindow) }
    fun onConfigurationChanged(newConfig: Configuration) =
        guard("onConfig") { it.onConfigurationChanged(newConfig) }
    fun onWindowFocusChanged(hasFocus: Boolean) =
        guard("onWindowFocus") { it.onWindowFocusChanged(hasFocus) }

    fun dispatchKeyEvent(event: KeyEvent): Boolean? {
        val d = delegate ?: return null
        return try {
            d.dispatchKeyEvent(event)
        } catch (t: Throwable) {
            handleDelegateCrash("activity:$slot:dispatchKeyEvent", t)
            null
        }
    }

    fun onBackPressed(): Boolean {
        val d = delegate ?: return false
        return try {
            d.onBackPressed()
        } catch (t: Throwable) {
            handleDelegateCrash("activity:$slot:onBackPressed", t)
            false
        }
    }

    fun onDestroy() {
        val d = delegate
        delegate = null
        if (d != null) {
            try { d.onDestroy() } catch (t: Throwable) { handleDelegateCrash("activity:$slot:onDestroy", t) }
        }
    }

    private inline fun guard(stage: String, block: (OsActivityDelegate) -> Unit) {
        val d = delegate ?: return
        try {
            block(d)
        } catch (t: Throwable) {
            handleDelegateCrash("activity:$slot:$stage", t)
        }
    }

    private fun handleDelegateCrash(where: String, t: Throwable) {
        Diag.error("OsShell", "delegate failed at $where", t)
        RuntimeManager.noteUncaughtCrash(activity, t)
    }
}

internal class OsServiceShell(private val slot: String, private val service: Service) {
    private var delegate: OsServiceDelegate? = null
    val isActive: Boolean get() = delegate != null

    fun attach(): Boolean {
        val created = OsDelegateRegistry.createService(slot, service) ?: return false
        return try {
            created.onCreate()
            delegate = created
            true
        } catch (t: Throwable) {
            Diag.error("OsShell", "service delegate $slot onCreate failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            delegate = null
            false
        }
    }

    fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int? {
        val d = delegate ?: return null
        return try { d.onStartCommand(intent, flags, startId) } catch (t: Throwable) {
            Diag.error("OsShell", "service delegate $slot onStartCommand failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }
    }

    fun onTaskRemoved(rootIntent: Intent?) = guard("onTaskRemoved") { it.onTaskRemoved(rootIntent) }
    fun onLowMemory() = guard("onLowMemory") { it.onLowMemory() }
    fun onTrimMemory(level: Int) = guard("onTrimMemory") { it.onTrimMemory(level) }

    fun onDestroy() {
        val d = delegate
        delegate = null
        if (d != null) {
            try { d.onDestroy() } catch (t: Throwable) {
                Diag.error("OsShell", "service delegate $slot onDestroy failed", t)
                RuntimeManager.noteUncaughtCrash(service, t)
            }
        }
    }

    private inline fun guard(stage: String, block: (OsServiceDelegate) -> Unit) {
        val d = delegate ?: return
        try { block(d) } catch (t: Throwable) {
            Diag.error("OsShell", "service delegate $slot $stage failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
        }
    }
}

internal class OsA11yShell(private val service: AccessibilityService) {
    private var delegate: OsAccessibilityDelegate? = null
    val isActive: Boolean get() = delegate != null

    fun attachOnConnected(): Boolean {
        val created = OsDelegateRegistry.createAccessibility(service) ?: return false
        return try {
            created.onServiceConnected(service)
            delegate = created
            true
        } catch (t: Throwable) {
            Diag.error("OsShell", "a11y delegate onServiceConnected failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            delegate = null
            false
        }
    }

    fun onAccessibilityEvent(event: AccessibilityEvent?): Boolean {
        val d = delegate ?: return false
        return try {
            d.onAccessibilityEvent(service, event)
            true
        } catch (t: Throwable) {
            Diag.error("OsShell", "a11y delegate onAccessibilityEvent failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            false
        }
    }

    fun onKeyEvent(event: KeyEvent?): Boolean? {
        val d = delegate ?: return null
        return try { d.onKeyEvent(service, event) } catch (t: Throwable) {
            Diag.error("OsShell", "a11y delegate onKeyEvent failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }
    }

    fun onInterrupt(): Boolean {
        val d = delegate ?: return false
        try { d.onInterrupt(service) } catch (t: Throwable) { RuntimeManager.noteUncaughtCrash(service, t) }
        return true
    }

    fun onUnbind(intent: Intent?): Boolean {
        val d = delegate ?: return false
        return try { d.onUnbind(service, intent) } catch (t: Throwable) {
            RuntimeManager.noteUncaughtCrash(service, t)
            false
        }
    }

    fun onLowMemory() { delegate?.let { try { it.onLowMemory(service) } catch (_: Throwable) { } } }
    fun onTrimMemory(level: Int) { delegate?.let { try { it.onTrimMemory(service, level) } catch (_: Throwable) { } } }

    fun onDestroy() {
        val d = delegate
        delegate = null
        d?.let { try { it.onDestroy(service) } catch (_: Throwable) { } }
    }
}

internal class OsListenerShell(private val service: NotificationListenerService) {
    private var delegate: OsNotificationListenerDelegate? = null
    val isActive: Boolean get() = delegate != null

    fun attachOnCreate(): Boolean {
        val created = OsDelegateRegistry.createNotificationListener(service) ?: return false
        return try {
            created.onCreate(service)
            delegate = created
            true
        } catch (t: Throwable) {
            Diag.error("OsShell", "listener delegate onCreate failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            delegate = null
            false
        }
    }

    fun onConnected(): Boolean {
        val d = delegate ?: return false
        return try { d.onListenerConnected(service); true } catch (t: Throwable) {
            RuntimeManager.noteUncaughtCrash(service, t); false
        }
    }

    fun onDisconnected(): Boolean {
        val d = delegate ?: return false
        return try { d.onListenerDisconnected(service); true } catch (t: Throwable) {
            RuntimeManager.noteUncaughtCrash(service, t); false
        }
    }

    fun onPosted(sbn: StatusBarNotification?): Boolean {
        val d = delegate ?: return false
        return try { d.onNotificationPosted(service, sbn); true } catch (t: Throwable) {
            RuntimeManager.noteUncaughtCrash(service, t); false
        }
    }

    fun onDestroy() {
        val d = delegate
        delegate = null
        d?.let { try { it.onDestroy(service) } catch (_: Throwable) { } }
    }
}

internal class OsJobShell(private val slot: String, private val service: JobService) {
    private var delegate: OsJobDelegate? = null

    fun onStartJob(params: JobParameters?): Boolean? {
        val d = delegate ?: OsDelegateRegistry.createJob(slot, service)?.also { delegate = it } ?: return null
        return try { d.onStartJob(service, params) } catch (t: Throwable) {
            Diag.error("OsShell", "job delegate $slot onStartJob failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }
    }

    fun onStopJob(params: JobParameters?): Boolean? {
        val d = delegate ?: return null
        return try { d.onStopJob(service, params) } catch (t: Throwable) {
            Diag.error("OsShell", "job delegate $slot onStopJob failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }
    }
}

internal object OsBroadcastShell {
    fun dispatch(context: Context, slot: String, intent: Intent?): Boolean =
        OsDelegateRegistry.dispatchBroadcast(context, slot, intent)
}

internal object OsDelegateRegistry {
    fun createActivity(slot: String, activity: Activity): OsActivityDelegate? =
        try { RuntimeManager.withFallback { it.createActivityDelegate(slot, activity) } } catch (t: Throwable) {
            Diag.error("OsShell", "createActivity($slot) failed", t)
            RuntimeManager.noteUncaughtCrash(activity, t)
            null
        }

    fun createService(slot: String, service: Service): OsServiceDelegate? =
        try { RuntimeManager.withFallback { it.createServiceDelegate(slot, service) } } catch (t: Throwable) {
            Diag.error("OsShell", "createService($slot) failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }

    fun createAccessibility(service: AccessibilityService): OsAccessibilityDelegate? =
        try { RuntimeManager.withFallback { it.createAccessibilityDelegate(service) } } catch (t: Throwable) {
            Diag.error("OsShell", "createAccessibility failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }

    fun createNotificationListener(service: NotificationListenerService): OsNotificationListenerDelegate? =
        try { RuntimeManager.withFallback { it.createNotificationListenerDelegate(service) } } catch (t: Throwable) {
            Diag.error("OsShell", "createNotificationListener failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }

    fun createJob(slot: String, service: JobService): OsJobDelegate? =
        try { RuntimeManager.withFallback { it.createJobDelegate(slot, service) } } catch (t: Throwable) {
            Diag.error("OsShell", "createJob($slot) failed", t)
            RuntimeManager.noteUncaughtCrash(service, t)
            null
        }

    fun dispatchBroadcast(context: Context, slot: String, intent: Intent?): Boolean =
        try { RuntimeManager.withFallback { it.onBroadcast(context, slot, intent) } } catch (t: Throwable) {
            Diag.error("OsShell", "onBroadcast($slot) failed", t)
            RuntimeManager.noteUncaughtCrash(context, t)
            false
        }

    fun observeGateTick(
        context: Context,
        awake: Boolean,
        monitoring: Boolean,
        free: Boolean,
        isTv: Boolean,
        pkg: String?,
        ownForeground: Boolean,
        ownMultiWindow: Boolean,
        floatingCoexist: Boolean,
        statusReason: String,
        hasGate: Boolean
    ): org.json.JSONObject? {
        val payloadJson = org.json.JSONObject()
            .put("awake", awake)
            .put("monitoring", monitoring)
            .put("free", free)
            .put("isTv", isTv)
            .put("pkg", pkg.orEmpty())
            .put("ownForeground", ownForeground)
            .put("ownMultiWindow", ownMultiWindow)
            .put("floatingCoexist", floatingCoexist)
            .put("statusReason", statusReason)
            .put("hasGate", hasGate)
            .toString()
        return try {
            RuntimeManager.withFallback { it.onGateTickObserve(payloadJson) }
                ?.takeIf { it.isNotBlank() }
                ?.let { org.json.JSONObject(it) }
        } catch (t: Throwable) {
            Diag.warn("OsShell", "onGateTickObserve failed: ${t.javaClass.simpleName}")
            RuntimeManager.noteUncaughtCrash(context, t)
            null
        }
    }
}
