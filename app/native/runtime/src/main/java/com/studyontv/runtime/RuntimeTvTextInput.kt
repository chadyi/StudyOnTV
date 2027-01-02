package com.studyontv.runtime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.studyontv.host.OsActivityDelegate
import com.studyontv.host.OsKernel
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 托管于 `:runtime` 的电视端软键盘输入页（经宿主 `ProxyActivity` 承载）：
 * 兼容已发布的 v0.7.8 / v0.7.9 底座，免重装主包即可生效。
 * 解决部分电视固件在 onCreate 阶段吞掉 showSoftInput、遥控器确定键不呼出键盘及缺少输入法诊断日志的问题。
 */
object RuntimeTvTextInput {
    const val SLOT = "proxy:tv_text_input"
    private const val HOST_VERSION_INLINE_OVERLAY_INPUT = 89
    private const val KEYBOARD_RETRY_DELAY_MS = 160L
    private const val WINDOW_FOCUS_FALLBACK_MS = 260L
    private const val RESULT_TTL_MS = 300_000L

    private data class InputResult(
        val accepted: Boolean,
        val text: String,
        val completedAtMs: Long
    )

    private val seq = AtomicLong(0L)
    private val results = ConcurrentHashMap<String, InputResult>()
    @Volatile private var activeRequestId: String = ""

    /**
     * 路由策略：
     * - v0.7.8 / v0.7.9（versionCode <= 88）宿主没有悬浮内嵌输入，全部走 `:runtime` 加固键盘页；
     * - v0.7.10+（versionCode >= 89）悬浮层模式交回宿主内嵌输入以保小米电视 Android 14 防强停，全屏学习页继续走 `:runtime`。
     */
    fun shouldUseRuntimeInput(
        hostVersionCode: Int,
        isTv: Boolean,
        hasGateOverlay: Boolean,
        hasKernel: Boolean
    ): Boolean {
        if (!isTv || !hasKernel) return false
        if (hostVersionCode < HOST_VERSION_INLINE_OVERLAY_INPUT) return true
        return !hasGateOverlay
    }

    fun formatImeSummary(packages: List<String>): String =
        if (packages.isEmpty()) "none" else "${packages.size}[${packages.take(4).joinToString(",")}]"

    fun shouldSummonKeyboardOnKey(keyCode: Int, action: Int, keyboardActive: Boolean): Boolean {
        if (action != KeyEvent.ACTION_UP) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER -> true
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> !keyboardActive
            else -> false
        }
    }

    fun shouldHandOffToGateActivity(fromOverlay: Boolean, passwordMode: Boolean): Boolean =
        fromOverlay && !passwordMode

    internal fun resetInMemoryState() {
        results.clear()
        activeRequestId = ""
    }

    internal fun open(kernel: OsKernel, gatePolicy: RuntimeGatePolicy, payloadJson: String): String {
        val useRuntime = shouldUseRuntimeInput(
            hostVersionCode = kernel.env.versionCode,
            isTv = kernel.bridge.isTv(),
            hasGateOverlay = gatePolicy.lastTickHasGateOverlay(),
            hasKernel = true
        )
        if (!useRuntime) return JSONObject().put("ok", false).put("handled", false).toString()

        val input = try { JSONObject(payloadJson) } catch (_: Throwable) { JSONObject() }
        val requestId = input.optString("requestId").trim().ifEmpty { "rtin_${seq.incrementAndGet()}" }
        val draft = input.optString("draft")
        val prompt = input.optString("prompt")
        val subject = input.optString("subject")
        val passwordMode = input.optBoolean("passwordMode", false)

        val openedFromOverlay = gatePolicy.lastTickHasGateOverlay()
        pruneExpiredResults(gatePolicy.nowElapsedMs())
        results.remove(requestId)
        activeRequestId = requestId
        gatePolicy.beginTextInputGrace(gatePolicy.nowElapsedMs(), 2_500L)

        val extras = Bundle().apply {
            putString("requestId", requestId)
            putString("draft", draft)
            putString("prompt", prompt)
            putString("subject", subject)
            putBoolean("passwordMode", passwordMode)
            putBoolean("fromOverlay", openedFromOverlay)
        }
        val opened = kernel.openProxyActivity(
            SLOT,
            extras,
            flags = Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        )
        if (!opened) {
            if (activeRequestId == requestId) activeRequestId = ""
            return JSONObject().put("ok", false).put("handled", false).toString()
        }
        return JSONObject()
            .put("ok", true)
            .put("handled", true)
            .put("requestId", requestId)
            .toString()
    }

    fun complete(requestId: String, accepted: Boolean, text: String, nowMs: Long) {
        if (requestId.isEmpty()) return
        if (activeRequestId == requestId) activeRequestId = ""
        results[requestId] = InputResult(accepted = accepted, text = text, completedAtMs = nowMs)
    }

    internal fun takeResult(requestId: String): String {
        val id = requestId.trim()
        if (id.isEmpty()) return JSONObject().put("ready", false).put("pending", false).toString()
        val found = results.remove(id)
        if (found != null) {
            return JSONObject()
                .put("ready", true)
                .put("accepted", found.accepted)
                .put("text", found.text)
                .toString()
        }
        return JSONObject()
            .put("ready", false)
            .put("pending", activeRequestId == id)
            .toString()
    }

    private fun pruneExpiredResults(nowMs: Long) {
        val expired = ArrayList<String>()
        for (entry in results.entries) {
            if (nowMs - entry.value.completedAtMs > RESULT_TTL_MS) expired.add(entry.key)
        }
        for (key in expired) results.remove(key)
    }

    internal fun createDelegate(activity: Activity, kernel: OsKernel, gatePolicy: RuntimeGatePolicy): OsActivityDelegate =
        TvTextInputDelegate(activity, kernel, gatePolicy)

    private class TvTextInputDelegate(
        private val activity: Activity,
        private val kernel: OsKernel,
        private val gatePolicy: RuntimeGatePolicy
    ) : OsActivityDelegate {
        private var edit: EditText? = null
        private var mathDeck: RuntimeTvMathKeyboard.Deck? = null
        private var delivered = false
        private var pendingAutoKeyboard = false
        private var keyboardDiagLogged = false
        private val requestId: String get() = activity.intent?.getStringExtra("requestId").orEmpty()
        private val passwordMode: Boolean get() = activity.intent?.getBooleanExtra("passwordMode", false) == true
        private val fromOverlay: Boolean get() = activity.intent?.getBooleanExtra("fromOverlay", false) == true

        private fun isDarkTheme(): Boolean {
            val mode = try { JSONObject(kernel.bridge.configJson()).optString("theme") } catch (_: Throwable) { "" }
            return when (mode) {
                "light" -> false
                "dark" -> true
                else -> if (kernel.bridge.isTv() && mode.isEmpty()) true
                else (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
        }

        private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

        private fun shape(color: Int, radiusDp: Int, strokeDp: Int = 0, strokeColor: Int = 0): GradientDrawable =
            GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(radiusDp).toFloat()
                if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
            }

        override fun onCreate(savedInstanceState: Bundle?) {
            val prompt = activity.intent?.getStringExtra("prompt").orEmpty()
            val subject = activity.intent?.getStringExtra("subject").orEmpty()
            val highlightMathToggle = !passwordMode && RuntimeTvMathKeyboard.looksLikeMathPrompt(prompt, subject)
            // 默认始终保留系统输入法，避免在 TCL 等电视上屏蔽英文与拼音键盘；数学符号键盘按需展开。
            activity.window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
            val dark = isDarkTheme()
            val bg = if (dark) 0xFF141414.toInt() else 0xFFF4F4F4.toInt()
            val surface = if (dark) 0xFF222222.toInt() else 0xFFFFFFFF.toInt()
            val surface2 = if (dark) 0xFF2A2A2A.toInt() else 0xFFE9E9E9.toInt()
            val fg = if (dark) 0xFFE8E8E8.toInt() else 0xFF1E1E1E.toInt()
            val muted = if (dark) 0xFFA3A3A3.toInt() else 0xFF666666.toInt()
            val hintColor = if (dark) 0xFF6E6E6E.toInt() else 0xFF999999.toInt()
            val focusStroke = if (dark) 0xB8E5E5E5.toInt() else 0x801E1E1E.toInt()

            val scroll = ScrollView(activity).apply {
                isFillViewport = true
                setBackgroundColor(bg)
            }
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val hPad = dp(if (passwordMode) 64 else 48)
                val vPad = dp(if (passwordMode) 36 else 22)
                setPadding(hPad, vPad, hPad, dp(16))
            }
            root.addView(TextView(activity).apply {
                text = if (passwordMode) "家长验证" else "填写答案"
                textSize = if (passwordMode) 26f else 24f
                setTextColor(fg)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            if (prompt.isNotBlank()) {
                root.addView(TextView(activity).apply {
                    text = prompt.take(200)
                    textSize = 16f
                    setTextColor(muted)
                    maxLines = 3
                    setPadding(0, dp(6), 0, dp(10))
                }, LinearLayout.LayoutParams(-1, -2))
            }

            val input: EditText = if (passwordMode) EditText(activity) else RuntimeTvMathKeyboard.CaretEditText(activity, fg)
            input.apply {
                hint = if (passwordMode) "输入家长管理密码" else "用遥控器或输入法填写答案，完成后选择“确定”"
                inputType = if (passwordMode) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                minLines = if (passwordMode) 1 else 2
                maxLines = if (passwordMode) 1 else 3
                gravity = if (passwordMode) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 21) showSoftInputOnFocus = true
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), shape(surface, 14, 2, fg))
                    addState(intArrayOf(), shape(surface, 14))
                }
                setTextColor(fg)
                setHintTextColor(hintColor)
                textSize = 19f
                setPadding(dp(16), dp(12), dp(16), dp(12))
                val initial = activity.intent?.getStringExtra("draft").orEmpty()
                setText(initial)
                setSelection(text.length)
                setOnClickListener {
                    mathDeck?.collapseForSystemKeyboard()
                    showKeyboard(retryDelayed = true)
                }
                setOnKeyListener { _, keyCode, event ->
                    val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    val active = try { imm != null && imm.isActive(this) } catch (_: Exception) { false }
                    if (shouldSummonKeyboardOnKey(keyCode, event.action, active)) {
                        mathDeck?.collapseForSystemKeyboard()
                        showKeyboard(retryDelayed = true)
                        true
                    } else {
                        false
                    }
                }
                setOnEditorActionListener { _, action, _ ->
                    if (action == EditorInfo.IME_ACTION_DONE) {
                        finishWith(save = true)
                        true
                    } else {
                        false
                    }
                }
            }
            edit = input
            root.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

            if (passwordMode) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                fun addBtn(label: String, primary: Boolean, onClick: () -> Unit) {
                    val btn = Button(activity).apply {
                        text = label
                        textSize = 18f
                        isAllCaps = false
                        if (Build.VERSION.SDK_INT >= 21) {
                            elevation = 0f
                            stateListAnimator = null
                            backgroundTintList = null
                        }
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        minWidth = 0; minimumWidth = 0
                        minHeight = dp(48); minimumHeight = dp(48)
                        setPadding(dp(26), dp(10), dp(26), dp(10))
                        isFocusable = true
                        background = StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_focused), shape(surface2, 14, 2, focusStroke))
                            addState(intArrayOf(android.R.attr.state_pressed), shape(surface2, 14, 2, muted))
                            addState(intArrayOf(), shape(if (primary) surface2 else surface, 14))
                        }
                        setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(fg, fg)))
                        setOnClickListener { onClick() }
                    }
                    row.addView(btn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8); rightMargin = dp(8) })
                }
                addBtn("验证解锁", true) { finishWith(save = true) }
                addBtn("清空", false) { edit?.setText("") }
                addBtn("取消", false) { finishWith(save = false) }
                root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
            } else {
                val deck = RuntimeTvMathKeyboard.buildDeck(
                    context = activity,
                    edit = input,
                    dark = dark,
                    confirmLabel = "确定",
                    onConfirm = { finishWith(save = true) },
                    onCancel = { finishWith(save = false) },
                    onSystemKeyboard = { showKeyboard(retryDelayed = true) },
                    highlightMathToggle = highlightMathToggle
                )
                mathDeck = deck
                root.addView(deck.toolbar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
                root.addView(deck.body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }

            scroll.addView(root, LinearLayout.LayoutParams(-1, -2))
            activity.setContentView(scroll)
            input.requestFocus()
            pendingAutoKeyboard = true
            if (activity.hasWindowFocus()) {
                pendingAutoKeyboard = false
                showKeyboard(retryDelayed = true)
            } else {
                input.postDelayed({
                    if (pendingAutoKeyboard && !activity.isFinishing && !activity.isDestroyed) {
                        pendingAutoKeyboard = false
                        showKeyboard(retryDelayed = true)
                    }
                }, WINDOW_FOCUS_FALLBACK_MS)
            }
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (hasFocus && pendingAutoKeyboard) {
                pendingAutoKeyboard = false
                showKeyboard(retryDelayed = true)
            }
        }

        private fun showKeyboard(retryDelayed: Boolean) {
            val input = edit ?: return
            if (activity.isFinishing || activity.isDestroyed) return
            activity.window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
            if (Build.VERSION.SDK_INT >= 21) input.showSoftInputOnFocus = true
            val shouldLog = !keyboardDiagLogged
            if (shouldLog) keyboardDiagLogged = true
            input.requestFocus()
            input.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                val ok = attemptSoftKeyboard(input, allowToggle = !retryDelayed, logDiag = shouldLog, deferLogOnFail = retryDelayed)
                if (retryDelayed && !ok && !activity.isFinishing && !activity.isDestroyed) {
                    input.postDelayed({
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            attemptSoftKeyboard(input, allowToggle = true, logDiag = shouldLog, deferLogOnFail = false)
                        }
                    }, KEYBOARD_RETRY_DELAY_MS)
                }
            }
        }

        private fun attemptSoftKeyboard(
            input: EditText,
            allowToggle: Boolean,
            logDiag: Boolean,
            deferLogOnFail: Boolean
        ): Boolean {
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm == null) {
                if (logDiag && !deferLogOnFail) kernel.log("warn", "Input", "runtime keyboard imm=null")
                return false
            }
            val wasActive = try { imm.isActive(input) } catch (_: Exception) { false }
            if (!wasActive) {
                try { imm.restartInput(input) } catch (_: Exception) { }
            }
            val implicit = try { imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) } catch (_: Exception) { false }
            val forced = if (!implicit) try { imm.showSoftInput(input, InputMethodManager.SHOW_FORCED) } catch (_: Exception) { false } else false
            var toggled = false
            if (!implicit && !forced && allowToggle) {
                @Suppress("DEPRECATION")
                try {
                    imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                    toggled = true
                } catch (_: Exception) { }
            }
            val activeAfter = try { imm.isActive(input) } catch (_: Exception) { false }
            val ok = implicit || forced || activeAfter
            if (logDiag && (!deferLogOnFail || ok)) {
                val imes = try { imm.enabledInputMethodList.map { it.packageName } } catch (_: Exception) { emptyList() }
                kernel.log(
                    "info",
                    "Input",
                    "runtime keyboard focus=${input.hasFocus()} winFocus=${input.hasWindowFocus()} active=$wasActive->$activeAfter implicit=$implicit forced=$forced toggle=$toggled imes=${formatImeSummary(imes)}"
                )
            }
            return ok
        }

        private fun onReturningToCaller() {
            if (fromOverlay) {
                gatePolicy.beginTextInputGrace(gatePolicy.nowElapsedMs(), 0L)
                // v0.7.8/v0.7.9 从悬浮层切出到代理页后若直接 finish()，任务栈归零会掉回底层电视应用并触发强杀/重弹循环；
                // 答题模式先原地接力到全屏 GateActivity，由 localStorage 无缝恢复原题与待提交答案。
                val handedOff = if (shouldHandOffToGateActivity(fromOverlay = true, passwordMode = passwordMode)) {
                    val targetCls = kernel.componentClass("gate") ?: kernel.componentClass("main")
                    if (targetCls != null) {
                        try {
                            activity.startActivity(
                                Intent(activity, targetCls)
                                    .addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                                    )
                                    .putExtra("reason", "timeup")
                            )
                            true
                        } catch (e: Throwable) {
                            kernel.log("warn", "Input", "gate handoff failed: ${e.javaClass.simpleName}")
                            false
                        }
                    } else {
                        false
                    }
                } else {
                    false
                }
                if (!handedOff) {
                    try { kernel.bridge.refreshGateNow() } catch (_: Throwable) { }
                }
            } else {
                gatePolicy.beginTextInputGrace(gatePolicy.nowElapsedMs(), 800L)
            }
        }

        private fun finishWith(save: Boolean) {
            if (delivered) return
            delivered = true
            val value = edit?.text?.toString().orEmpty()
            complete(requestId, accepted = save, text = if (save) value else "", nowMs = gatePolicy.nowElapsedMs())
            onReturningToCaller()
            activity.finish()
        }

        override fun onDestroy() {
            if (!delivered && !activity.isChangingConfigurations) {
                delivered = true
                if (passwordMode) {
                    complete(requestId, accepted = false, text = "", nowMs = gatePolicy.nowElapsedMs())
                } else {
                    val draft = edit?.text?.toString().orEmpty()
                    complete(requestId, accepted = draft.isNotBlank(), text = draft, nowMs = gatePolicy.nowElapsedMs())
                }
                onReturningToCaller()
            }
            edit = null
            mathDeck = null
        }
    }
}
