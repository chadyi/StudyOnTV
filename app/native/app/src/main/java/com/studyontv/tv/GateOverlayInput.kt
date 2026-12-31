package com.studyontv.tv

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.studyontv.runtime.RuntimeTvMathKeyboard
import org.json.JSONObject

/**
 * 悬浮层内部原生输入框：不拉起新 Activity、不卸载悬浮层，
 * 避免部分电视系统（如 Android 14）在切 Activity 时触发后台清理导致进程被杀或答案丢失。
 */
internal class GateOverlayInput(private val context: Context) {
    private var panel: View? = null
    private var editor: EditText? = null
    private var voice: InlineVoiceSession? = null

    fun show(
        host: FrameLayout,
        targetWeb: WebView,
        draft: String,
        prompt: String,
        passwordMode: Boolean,
        voiceLanguage: String? = null
    ) {
        dismiss(targetWeb, notifyCancel = false)
        val dp = context.resources.displayMetrics.density
        val language = voiceLanguage?.takeUnless { passwordMode }
        val tvMathPad = !passwordMode && DeviceBridge.isTv(context)
        val preferMathPad = tvMathPad && language == null && RuntimeTvMathKeyboard.looksLikeMathPrompt(prompt, AnswerInput.subject())
        val scroll = object : ScrollView(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    val cur = editor
                    if (cur != null) {
                        commit(cur, targetWeb, accepted = false)
                        return true
                    }
                }
                if (language != null && (event.keyCode == KeyEvent.KEYCODE_SEARCH || event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST)) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggleVoice(language)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setBackgroundColor(TvUi.background(context))
            isClickable = true
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val hPad = ((if (tvMathPad) 36 else 64) * dp).toInt()
            val vPad = ((if (tvMathPad) 18 else 24) * dp).toInt()
            setPadding(hPad, vPad, hPad, (16 * dp).toInt())
        }
        content.addView(TextView(context).apply {
            text = if (passwordMode) "家长验证" else "填写答案"
            textSize = if (tvMathPad) 22f else 26f
            setTextColor(TvUi.foreground(context))
        })
        if (prompt.isNotBlank()) {
            content.addView(TextView(context).apply {
                text = prompt.take(200)
                textSize = if (tvMathPad) 15f else 16f
                setTextColor(TvUi.muted(context))
                maxLines = if (tvMathPad) 2 else 3
                setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
            }, LinearLayout.LayoutParams(-1, -2))
        }

        // 不用函数内 lateinit var + 局部函数：避免 Kotlin 2.0 生成 Ref$ObjectRef 与
        // throwUninitializedPropertyAccessException + aconst_null 在部分 Android 10 ART 上触发 VerifyError。
        val edit: EditText = if (tvMathPad) RuntimeTvMathKeyboard.CaretEditText(context, TvUi.foreground(context)) else EditText(context)
        edit.hint = if (passwordMode) "输入家长管理密码" else "用遥控器或输入法填写答案，完成后选“确定”"
        edit.inputType = if (passwordMode) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        edit.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        edit.minLines = if (passwordMode || tvMathPad) 1 else 2
        edit.maxLines = if (passwordMode) 1 else if (tvMathPad) 2 else 5
        edit.gravity = if (tvMathPad) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 21) edit.showSoftInputOnFocus = !preferMathPad
        TvUi.field(edit)
        if (tvMathPad) {
            edit.textSize = 19f
            edit.setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }
        edit.setText(draft)
        edit.setSelection(edit.text.length)
        edit.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 21) edit.showSoftInputOnFocus = true
            showKeyboard(edit)
        }
        edit.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                commit(edit, targetWeb, accepted = true)
                true
            } else {
                false
            }
        }
        edit.setOnKeyListener { _, keyCode, event ->
            when {
                keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP -> {
                    commit(edit, targetWeb, accepted = false)
                    true
                }
                shouldSummonKeyboardOnKey(keyCode, event.action, isSoftKeyboardActive(context, edit)) -> {
                    if (Build.VERSION.SDK_INT >= 21) edit.showSoftInputOnFocus = true
                    showKeyboard(edit)
                    true
                }
                else -> false
            }
        }
        content.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })

        var initialMathFocus: View? = null
        if (tvMathPad) {
            val notice = if (language != null) {
                TvUi.text(context, "", 15f, TvUi.muted(context)).apply { visibility = View.GONE }
            } else null
            val deck = RuntimeTvMathKeyboard.buildDeck(
                context = context,
                edit = edit,
                dark = TvUi.dark(context),
                confirmLabel = "确定",
                onConfirm = { commit(edit, targetWeb, accepted = true) },
                onCancel = { commit(edit, targetWeb, accepted = false) },
                onSystemKeyboard = { showKeyboard(edit) },
                onVoice = if (language != null) { { toggleVoice(language) } } else null,
                onClear = {
                    voice?.cancel()
                    edit.setText("")
                    edit.invalidate()
                }
            )
            val vBtn = deck.voiceButton
            if (language != null && vBtn != null && notice != null) {
                content.addView(notice)
                voice = InlineVoiceSession { state, text ->
                    if (editor === edit) updateVoice(vBtn, edit, notice, state, text)
                }
            }
            content.addView(deck.toolbar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt() })
            content.addView(deck.body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
            initialMathFocus = deck.firstKeyView()
        } else {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            addActionButton(row, edit, targetWeb, dp, if (passwordMode) "验证解锁" else "确定", primary = true) {
                commit(edit, targetWeb, accepted = true)
            }
            if (language != null) {
                val button = addActionButton(row, edit, targetWeb, dp, "语音输入 / 重录", primary = false) {
                    toggleVoice(language)
                }
                val notice = TvUi.text(context, "", 16f, TvUi.muted(context)).apply { visibility = View.GONE }
                content.addView(notice)
                voice = InlineVoiceSession { state, text ->
                    if (editor === edit) updateVoice(button, edit, notice, state, text)
                }
            }
            addActionButton(row, edit, targetWeb, dp, "清空", primary = false) {
                voice?.cancel()
                edit.setText("")
            }
            addActionButton(row, edit, targetWeb, dp, "取消", primary = false) {
                commit(edit, targetWeb, accepted = false)
            }
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (20 * dp).toInt() })
        }
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        host.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        panel = scroll
        editor = edit
        if (preferMathPad && initialMathFocus != null) {
            initialMathFocus.requestFocus()
        } else {
            edit.requestFocus()
            edit.post {
                if (editor !== edit) return@post
                if (language != null) toggleVoice(language) else showKeyboard(edit, retryDelayed = true, logDiag = true)
            }
        }
    }

    private fun toggleVoice(language: String) {
        val session = voice ?: return
        if (!session.stopIfActive()) session.start(context, SpeechReader.recognitionLanguage(language))
    }

    private fun updateVoice(button: Button, edit: EditText, notice: TextView, state: String, text: String) {
        button.text = when (state) {
            "recording", "partial" -> "停止并识别"
            "checking" -> "正在识别…"
            else -> "语音输入 / 重录"
        }
        if (state != "idle") notice.visibility = View.GONE
        if (state == "result" || state == "partial") {
            edit.setText(text)
            edit.setSelection(edit.text.length)
        } else if (state == "error") {
            // 悬浮窗没有 Activity 可申请权限；识别不可用时，保留原稿并在原地打开键盘。
            notice.text = text
            notice.visibility = View.VISIBLE
            showKeyboard(edit)
        }
    }

    private fun showKeyboard(edit: EditText, retryDelayed: Boolean = false, logDiag: Boolean = false) {
        if (editor !== edit) return
        voice?.cancel()
        requestSoftKeyboard(
            context = context,
            edit = edit,
            isStillActive = { editor === edit },
            retryDelayed = retryDelayed,
            logDiag = logDiag,
            source = "overlay"
        )
    }

    private fun commit(edit: EditText, targetWeb: WebView, accepted: Boolean) {
        // 输入法「完成」与遥控器「确定」可能相继送达，只接受当前面板的一次回填。
        if (editor !== edit) return
        val text = edit.text?.toString().orEmpty()
        dismiss(targetWeb, notifyCancel = false)
        if (accepted) {
            val payload = JSONObject().put("text", text).toString()
            targetWeb.post {
                try { targetWeb.evaluateJavascript("window.SOTV_INPUT&&SOTV_INPUT($payload)", null) } catch (_: Throwable) { }
                targetWeb.requestFocus()
            }
        } else {
            targetWeb.post {
                try { targetWeb.evaluateJavascript("window.SOTV_INPUT_CANCEL&&SOTV_INPUT_CANCEL()", null) } catch (_: Throwable) { }
                targetWeb.requestFocus()
            }
        }
    }

    private fun addActionButton(
        row: LinearLayout,
        edit: EditText,
        targetWeb: WebView,
        dp: Float,
        label: String,
        primary: Boolean,
        action: () -> Unit
    ): Button {
        val btn = TvUi.button(context, label, primary, action)
        btn.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                commit(edit, targetWeb, accepted = false)
                true
            } else {
                false
            }
        }
        row.addView(btn, LinearLayout.LayoutParams(-2, -2).apply {
            leftMargin = (8 * dp).toInt()
            rightMargin = (8 * dp).toInt()
        })
        return btn
    }

    fun dismiss(targetWeb: WebView?, notifyCancel: Boolean) {
        val current = panel ?: return
        panel = null
        editor = null
        voice?.cancel()
        voice = null
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = current.findFocus()?.windowToken ?: current.windowToken
        if (token != null) imm?.hideSoftInputFromWindow(token, 0)
        (current.parent as? ViewGroup)?.removeView(current)
        if (notifyCancel) {
            targetWeb?.post {
                try { targetWeb.evaluateJavascript("window.SOTV_INPUT_CANCEL&&SOTV_INPUT_CANCEL()", null) } catch (_: Throwable) { }
            }
        }
    }

    companion object {
        private const val KEYBOARD_RETRY_DELAY_MS = 160L

        internal fun formatImeSummary(packages: List<String>): String =
            if (packages.isEmpty()) "none" else "${packages.size}[${packages.take(4).joinToString(",")}]"

        internal fun shouldSummonKeyboardOnKey(keyCode: Int, action: Int, keyboardActive: Boolean): Boolean {
            if (action != KeyEvent.ACTION_UP) return false
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER -> true
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> !keyboardActive
                else -> false
            }
        }

        internal fun isSoftKeyboardActive(context: Context, edit: EditText): Boolean {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
            return try { imm.isActive(edit) } catch (_: Exception) { false }
        }

        private fun attemptSoftKeyboard(
            context: Context,
            edit: EditText,
            allowToggle: Boolean,
            logDiag: Boolean,
            deferLogOnFail: Boolean,
            source: String
        ): Boolean {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm == null) {
                if (logDiag && !deferLogOnFail) Diag.warn("Input", "$source keyboard imm=null")
                return false
            }
            val wasActive = try { imm.isActive(edit) } catch (_: Exception) { false }
            if (!wasActive) {
                try { imm.restartInput(edit) } catch (_: Exception) { }
            }
            val implicit = try { imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT) } catch (_: Exception) { false }
            val forced = if (!implicit) try { imm.showSoftInput(edit, InputMethodManager.SHOW_FORCED) } catch (_: Exception) { false } else false
            var toggled = false
            if (!implicit && !forced && allowToggle) {
                @Suppress("DEPRECATION")
                try {
                    imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                    toggled = true
                } catch (_: Exception) { }
            }
            val activeAfter = try { imm.isActive(edit) } catch (_: Exception) { false }
            val ok = implicit || forced || activeAfter
            if (logDiag && (!deferLogOnFail || ok)) {
                val imes = try { imm.enabledInputMethodList.map { it.packageName } } catch (_: Exception) { emptyList() }
                Diag.info(
                    "Input",
                    "$source keyboard focus=${edit.hasFocus()} winFocus=${edit.hasWindowFocus()} active=$wasActive->$activeAfter implicit=$implicit forced=$forced toggle=$toggled imes=${formatImeSummary(imes)}"
                )
            }
            return ok
        }

        /**
         * 统一软键盘拉起策略：先确保焦点与输入连接就绪，依次尝试 SHOW_IMPLICIT / SHOW_FORCED；
         * 首次拉起若因窗口刚获取焦点或电视输入法绑定偏慢失败，160ms 后补试并在最终仍失败时兜底 toggleSoftInput。
         */
        internal fun requestSoftKeyboard(
            context: Context,
            edit: EditText,
            isStillActive: () -> Boolean,
            retryDelayed: Boolean = false,
            logDiag: Boolean = false,
            source: String = "input"
        ) {
            if (!isStillActive()) return
            edit.requestFocus()
            edit.post {
                if (!isStillActive()) return@post
                val ok = attemptSoftKeyboard(context, edit, allowToggle = !retryDelayed, logDiag = logDiag, deferLogOnFail = retryDelayed, source = source)
                if (retryDelayed && !ok && isStillActive()) {
                    edit.postDelayed({
                        if (isStillActive()) {
                            attemptSoftKeyboard(context, edit, allowToggle = true, logDiag = logDiag, deferLogOnFail = false, source = source)
                        }
                    }, KEYBOARD_RETRY_DELAY_MS)
                }
            }
        }
    }
}
