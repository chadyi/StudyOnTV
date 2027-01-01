package com.studyontv.tv

import android.os.SystemClock
import android.view.KeyEvent
import android.webkit.WebView

/**
 * 把遥控器方向键 / OK / 返回以及热更内核扩展快捷键转发给学习页里的 `window.TV`。
 * 电源键、音量键与系统 Home 键绝不截获；扩展按键映射交由 `:runtime` 决定，支持免重装热更。
 */
class RemoteKeys(private val openParent: () -> Unit) {
    private var upCount = 0
    private var lastUp = 0L

    private fun isReservedSystemKey(code: Int): Boolean =
        MainActivity.isPowerKey(code) ||
            code == KeyEvent.KEYCODE_VOLUME_UP ||
            code == KeyEvent.KEYCODE_VOLUME_DOWN ||
            code == KeyEvent.KEYCODE_VOLUME_MUTE ||
            code == KeyEvent.KEYCODE_HOME

    /** @return true 表示已处理该按键 */
    fun handle(web: WebView?, event: KeyEvent): Boolean {
        val code = event.keyCode
        if (isReservedSystemKey(code)) return false
        val coreJs = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "move('left')"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "move('right')"
            KeyEvent.KEYCODE_DPAD_UP -> "move('up')"
            KeyEvent.KEYCODE_DPAD_DOWN -> "move('down')"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "select()"
            KeyEvent.KEYCODE_BACK -> "back()"
            else -> null
        }
        val js = coreJs ?: resolveRuntimeKeyJs(code).takeIf { it.isNotEmpty() } ?: return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // 长按 OK / 返回 / 快捷键不重复触发
        if (event.repeatCount > 0 && (coreJs == null || js == "select()" || js == "back()")) return true
        if (code != KeyEvent.KEYCODE_DPAD_UP && event.repeatCount == 0) upCount = 0
        if (web == null) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) countUp(event)
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            web.evaluateJavascript("window.TV?TV.move('up'):null") { result -> if (result != "true") countUp(event) }
        } else {
            web.evaluateJavascript("window.TV&&TV.$js", null)
        }
        return true
    }

    private fun resolveRuntimeKeyJs(keyCode: Int): String = try {
        RuntimeManager.withFallback { it.handleBridge("remote_key_js", keyCode.toString()) }.orEmpty().trim()
    } catch (_: Throwable) {
        ""
    }

    private fun countUp(event: KeyEvent) {
        if (event.repeatCount > 0) return
        val now = SystemClock.elapsedRealtime()
        upCount = if (now - lastUp < 900) upCount + 1 else 1
        lastUp = now
        if (upCount >= 5) { upCount = 0; openParent() }
    }
}
