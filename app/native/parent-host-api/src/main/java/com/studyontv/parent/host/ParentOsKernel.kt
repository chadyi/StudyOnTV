package com.studyontv.parent.host

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import java.io.File

/**
 * 家长端操作系统级组件委托契约（零业务概念）：
 * `:parent` 仅作为零敏感权限 Manifest 壳与引导加载器，
 * 首页、局域网控制台、无线 ADB 装机向导及未来扩展页全部通过 [ParentActivityDelegate] 由 `:parent-runtime` 接管。
 */
interface ParentActivityDelegate {
    fun onCreate(savedInstanceState: Bundle?) {}
    fun onStart() {}
    fun onResume() {}
    fun onPause() {}
    fun onStop() {}
    fun onDestroy() {}
    fun onNewIntent(intent: Intent?) {}
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {}
    fun dispatchKeyEvent(event: KeyEvent): Boolean? = null
    fun onBackPressed(): Boolean = false
    fun onConfigurationChanged(newConfig: Configuration) {}
}

/** 家长端引导加载器控制原语：支持验签安装新软件槽位、回滚内置槽位与能力探测。 */
interface ParentBootloaderControl {
    fun statusJson(): String
    fun activeAssetsDir(): File?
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

/** 家长端操作系统内核句柄：向 `:parent-runtime` 暴露真实系统上下文、占位 Activity 槽位与引导器能力。 */
interface ParentOsKernel {
    val appContext: Context
    val env: ParentHostEnv
    val bridge: ParentHostBridge
    val bootloader: ParentBootloaderControl

    fun hostResId(type: String, name: String): Int
    fun fileProviderAuthority(): String
    fun componentClass(slot: String): Class<*>?
    fun openProxyActivity(slot: String, extras: Bundle = Bundle(), flags: Int = 0): Boolean
    fun log(level: String, tag: String, message: String)
}
