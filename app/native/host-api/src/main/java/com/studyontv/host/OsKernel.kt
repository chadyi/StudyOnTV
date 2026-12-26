package com.studyontv.host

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
import java.io.File

/**
 * 操作系统级组件委托契约（零业务概念）：
 * 宿主 APK 仅作为 Android Manifest 组件壳与引导加载器，
 * 将真实系统组件实例及全部生命周期原样转发给软件本体（`:runtime`）。
 */
interface OsActivityDelegate {
    fun onCreate(savedInstanceState: Bundle?) {}
    fun onStart() {}
    fun onResume() {}
    fun onPause() {}
    fun onStop() {}
    fun onDestroy() {}
    fun onNewIntent(intent: Intent?) {}
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {}
    /** 返回 null 表示不拦截，交由 Activity.super.dispatchKeyEvent 继续处理。 */
    fun dispatchKeyEvent(event: KeyEvent): Boolean? = null
    /** 返回 true 表示已消费返回键，false 表示交由 Activity.super.onBackPressed。 */
    fun onBackPressed(): Boolean = false
    fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {}
    fun onConfigurationChanged(newConfig: Configuration) {}
    fun onWindowFocusChanged(hasFocus: Boolean) {}
}

interface OsServiceDelegate {
    fun onCreate() {}
    /** 返回 null 表示由宿主默认返回 START_STICKY。 */
    fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int? = null
    fun onDestroy() {}
    fun onTaskRemoved(rootIntent: Intent?) {}
    fun onLowMemory() {}
    fun onTrimMemory(level: Int) {}
}

interface OsAccessibilityDelegate {
    fun onServiceConnected(service: AccessibilityService) {}
    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent?) {}
    /** 返回 null 表示不消费，交由系统/宿主继续处理。 */
    fun onKeyEvent(service: AccessibilityService, event: KeyEvent?): Boolean? = null
    fun onInterrupt(service: AccessibilityService) {}
    fun onUnbind(service: AccessibilityService, intent: Intent?): Boolean = false
    fun onLowMemory(service: AccessibilityService) {}
    fun onTrimMemory(service: AccessibilityService, level: Int) {}
    fun onDestroy(service: AccessibilityService) {}
}

interface OsNotificationListenerDelegate {
    fun onCreate(service: NotificationListenerService) {}
    fun onListenerConnected(service: NotificationListenerService) {}
    fun onListenerDisconnected(service: NotificationListenerService) {}
    fun onNotificationPosted(service: NotificationListenerService, sbn: StatusBarNotification?) {}
    fun onDestroy(service: NotificationListenerService) {}
}

interface OsJobDelegate {
    fun onStartJob(service: JobService, params: JobParameters?): Boolean? = null
    fun onStopJob(service: JobService, params: JobParameters?): Boolean? = null
}

/** 引导加载器控制原语：软件本体可自行发现并下载新软件槽位，交由引导器完成验签、落盘、切换与回滚。 */
interface OsBootloaderControl {
    fun statusJson(): String
    fun activeAssetsDir(): File?
    /**
     * 验签并安装软件本体热更包。
     * @param applyMode "live" 尝试进程内即时热切，"stage" 仅落盘待重启，"auto" 优先即时热切失败则落盘待重启。
     */
    fun installPackage(
        apkFile: File,
        expectedSha256: String = "",
        source: String = "runtime",
        applyMode: String = "auto"
    ): String
    fun rollbackToBuiltin(): String
    fun requestProcessRestart(reason: String = "runtime_update"): Boolean
    fun capabilities(): Set<String>
}

/** 宿主操作系统内核句柄：向软件本体暴露真实系统上下文、组件槽位、最小静态资源与引导器能力。 */
interface OsKernel {
    val appContext: Context
    val env: HostEnv
    val bridge: HostBridge
    val bootloader: OsBootloaderControl

    fun hostResId(type: String, name: String): Int
    fun fileProviderAuthority(): String
    fun componentClass(slot: String): Class<*>?
    fun openProxyActivity(
        slot: String,
        extras: Bundle = Bundle(),
        translucent: Boolean = false,
        flags: Int = 0
    ): Boolean

    fun activeAccessibilityService(): AccessibilityService?
    fun activeGateService(): Service?
    fun log(level: String, tag: String, message: String)
}
