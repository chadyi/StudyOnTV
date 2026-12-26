package com.studyontv.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent

/**
 * 操作系统通用占位 Activity 壳：
 * 自身零业务逻辑，所有生命周期全部原样转发给 `:runtime` 软件本体注册的槽位委托。
 */
open class ProxyActivity : Activity() {
    companion object {
        const val EXTRA_SLOT = "sotv_os_slot"
    }

    private var shell: OsActivityShell? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DeviceRuntime.ensure(this)
        val slot = intent?.getStringExtra(EXTRA_SLOT).orEmpty().trim()
        if (slot.isEmpty()) {
            finish()
            return
        }
        val host = OsActivityShell(slot, this)
        if (!host.attach(savedInstanceState)) {
            Diag.warn("OsShell", "no runtime delegate handled proxy slot=$slot")
            finish()
            return
        }
        shell = host
    }

    override fun onStart() {
        super.onStart()
        shell?.onStart()
    }

    override fun onResume() {
        super.onResume()
        shell?.onResume()
    }

    override fun onPause() {
        shell?.onPause()
        super.onPause()
    }

    override fun onStop() {
        shell?.onStop()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        shell?.onNewIntent(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        shell?.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        shell?.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        shell?.dispatchKeyEvent(event)?.let { return it }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (shell?.onBackPressed() == true) return
        super.onBackPressed()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        shell?.onMultiWindowModeChanged(isInMultiWindowMode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        shell?.onConfigurationChanged(newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        shell?.onWindowFocusChanged(hasFocus)
    }

    override fun onDestroy() {
        shell?.onDestroy()
        shell = null
        super.onDestroy()
    }
}

class TranslucentProxyActivity : ProxyActivity()
