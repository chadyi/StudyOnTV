package com.studyontv.parent

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import com.studyontv.parent.host.ParentActivityDelegate

/** 家长端 Activity 壳统一防崩转发器：热更软件接管页面抛错时自动脱钩并回退宿主内置视图。 */
internal class ParentActivityShell(private val slot: String, private val activity: Activity) {
    private var delegate: ParentActivityDelegate? = null
    val isActive: Boolean get() = delegate != null

    fun attach(savedInstanceState: Bundle?): Boolean {
        val created = try {
            ParentRuntimeManager.withFallback { it.createActivityDelegate(slot, activity) }
        } catch (t: Throwable) {
            ParentDiag.error("ParentOsShell", "createActivityDelegate($slot) failed", t)
            null
        } ?: return false
        return try {
            created.onCreate(savedInstanceState)
            delegate = created
            true
        } catch (t: Throwable) {
            ParentDiag.error("ParentOsShell", "delegate $slot onCreate failed, falling back", t)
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
    fun onConfigurationChanged(newConfig: Configuration) =
        guard("onConfigurationChanged") { it.onConfigurationChanged(newConfig) }

    fun dispatchKeyEvent(event: KeyEvent): Boolean? {
        val d = delegate ?: return null
        return try { d.dispatchKeyEvent(event) } catch (t: Throwable) {
            ParentDiag.error("ParentOsShell", "delegate $slot dispatchKeyEvent failed", t)
            null
        }
    }

    fun onBackPressed(): Boolean {
        val d = delegate ?: return false
        return try { d.onBackPressed() } catch (t: Throwable) {
            ParentDiag.error("ParentOsShell", "delegate $slot onBackPressed failed", t)
            false
        }
    }

    fun onDestroy() {
        val d = delegate
        delegate = null
        d?.let {
            try { it.onDestroy() } catch (t: Throwable) {
                ParentDiag.error("ParentOsShell", "delegate $slot onDestroy failed", t)
            }
        }
    }

    private inline fun guard(stage: String, block: (ParentActivityDelegate) -> Unit) {
        val d = delegate ?: return
        try { block(d) } catch (t: Throwable) {
            ParentDiag.error("ParentOsShell", "delegate $slot $stage failed", t)
        }
    }
}
