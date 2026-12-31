package com.studyontv.tv

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.studyontv.runtime.RuntimeTvMathKeyboard
import org.json.JSONObject

/**
 * 电视版填空 / 主观题作答页：网页里的输入框无法用遥控器打字，这里用原生输入框调出系统输入法，
 * 支持遥控器语音键（若电视装有语音识别）。方向键可在输入框和按钮之间移动。
 */
class TvTextInputActivity : Activity() {
    private lateinit var edit: EditText
    private lateinit var voiceButton: Button
    private var mathDeck: RuntimeTvMathKeyboard.Deck? = null
    /** DeepSeek 录音识别（家长面板填了 Key 才有）；为空时走系统进程内识别器，绝不跳外部应用 */
    private var capture: VoiceCapture.Session? = null
    private var recognizer: SpeechRecognizer? = null
    private var delivered = false
    private var cancelled = false
    private var pendingAutoKeyboard = false
    private var keyboardDiagLogged = false
    private val requestId get() = intent.getStringExtra("requestId") ?: ""
    /** 家长密码模式（#201）：单行掩码输入，不提供语音 / 多行答案 */
    private val passwordMode get() = intent.getBooleanExtra("passwordMode", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prompt = intent.getStringExtra("prompt").orEmpty()
        val subject = intent.getStringExtra("subject").orEmpty().ifBlank { AnswerInput.subject() }
        val voiceStart = !passwordMode && intent.getBooleanExtra("voice", false) && savedInstanceState == null
        val highlightMathToggle = !passwordMode && RuntimeTvMathKeyboard.looksLikeMathPrompt(prompt, subject)
        // 默认始终保留系统输入法，数学符号键盘按需展开，避免 TCL 等电视丢失英文与拼音输入。
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        val dp = resources.displayMetrics.density
        val dark = TvUi.dark(this)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(TvUi.background(this@TvTextInputActivity))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            val hPad = ((if (passwordMode) 64 else 48) * dp).toInt()
            val vPad = ((if (passwordMode) 36 else 22) * dp).toInt()
            setPadding(hPad, vPad, hPad, (16 * dp).toInt())
        }
        root.addView(TextView(this).apply {
            text = if (passwordMode) "家长验证" else "填写答案"
            textSize = if (passwordMode) 26f else 24f; setTextColor(TvUi.foreground(this@TvTextInputActivity))
        })
        if (prompt.isNotBlank()) root.addView(TextView(this).apply {
            text = prompt.take(200); textSize = 16f; setTextColor(TvUi.muted(this@TvTextInputActivity))
            maxLines = 3
            setPadding(0, (6 * dp).toInt(), 0, (10 * dp).toInt())
        }, LinearLayout.LayoutParams(-1, -2))
        edit = (if (passwordMode) EditText(this) else RuntimeTvMathKeyboard.CaretEditText(this, TvUi.foreground(this))).apply {
            hint = if (passwordMode) "输入家长管理密码" else "用遥控器或语音输入，完成后选择“确定”"
            inputType = if (passwordMode) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minLines = if (passwordMode) 1 else 2; maxLines = if (passwordMode) 1 else 3
            gravity = if (passwordMode) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 21) showSoftInputOnFocus = true
            TvUi.field(this)
            textSize = 19f
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            setText(savedInstanceState?.getString("draft") ?: intent.getStringExtra("draft").orEmpty())
            setSelection(text.length)
            setOnClickListener {
                mathDeck?.collapseForSystemKeyboard()
                showKeyboard(retryDelayed = true)
            }
            setOnKeyListener { _, keyCode, event ->
                if (GateOverlayInput.shouldSummonKeyboardOnKey(
                        keyCode,
                        event.action,
                        GateOverlayInput.isSoftKeyboardActive(this@TvTextInputActivity, this)
                    )
                ) {
                    mathDeck?.collapseForSystemKeyboard()
                    showKeyboard(retryDelayed = true)
                    true
                } else {
                    false
                }
            }
            setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { finishWith(true); true } else false }
        }
        root.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
        if (passwordMode) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            fun add(label: String, primary: Boolean = false, action: () -> Unit) =
                TvUi.button(this, label, primary, action).also { button ->
                    row.addView(button, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = (8 * dp).toInt(); rightMargin = (8 * dp).toInt() })
                }
            add("验证解锁", true) { finishWith(true) }
            add("清空") { edit.setText("") }
            add("取消") { finishWith(false) }
            root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (20 * dp).toInt() })
        } else {
            val deck = RuntimeTvMathKeyboard.buildDeck(
                context = this,
                edit = edit,
                dark = dark,
                confirmLabel = "确定",
                onConfirm = { finishWith(true) },
                onCancel = { finishWith(false) },
                onSystemKeyboard = { showKeyboard(retryDelayed = true) },
                onVoice = { voice() },
                highlightMathToggle = highlightMathToggle
            )
            mathDeck = deck
            voiceButton = deck.voiceButton!!
            root.addView(deck.toolbar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * dp).toInt() })
            root.addView(deck.body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        }
        scroll.addView(root, LinearLayout.LayoutParams(-1, -2))
        setContentView(scroll)
        edit.requestFocus()
        if (voiceStart) {
            edit.post { voice() }
        } else {
            pendingAutoKeyboard = true
            if (hasWindowFocus()) {
                pendingAutoKeyboard = false
                showKeyboard(retryDelayed = true)
            } else {
                // 部分电视系统在 onCreate 阶段尚未获得窗口焦点，等 onWindowFocusChanged(true) 再拉起，并留 260ms 兜底。
                edit.postDelayed({
                    if (pendingAutoKeyboard && !isFinishing && !isDestroyed) {
                        pendingAutoKeyboard = false
                        showKeyboard(retryDelayed = true)
                    }
                }, 260L)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && pendingAutoKeyboard) {
            pendingAutoKeyboard = false
            showKeyboard(retryDelayed = true)
        }
    }

    private fun showKeyboard(retryDelayed: Boolean = false) {
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        if (Build.VERSION.SDK_INT >= 21) edit.showSoftInputOnFocus = true
        val shouldLog = !keyboardDiagLogged
        if (shouldLog) keyboardDiagLogged = true
        GateOverlayInput.requestSoftKeyboard(
            context = this,
            edit = edit,
            isStillActive = { !isFinishing && !isDestroyed && capture == null && recognizer == null },
            retryDelayed = retryDelayed,
            logDiag = shouldLog,
            source = "activity"
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 遥控器的语音键 / 搜索键直接进入进程内语音输入（密码模式不录音）
        if (!passwordMode && event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_SEARCH || event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST)) { voice(); return true }
        return super.dispatchKeyEvent(event)
    }

    /**
     * 语音输入：优先走 DeepSeek 录音识别，否则走进程内 SpeechRecognizer。
     * 不再发隐式 startActivityForResult(ACTION_RECOGNIZE_SPEECH)：小米盒子等 TV ROM 常由语音助手或音乐搜索抢注该 Action，
     * 触发后会直接跳出答题页进入无关应用且无法回传识别结果。
     */
    private fun voice() {
        if (passwordMode) return
        pendingAutoKeyboard = false
        mathDeck?.collapseForSystemKeyboard()
        capture?.let { session ->
            if (session.active) { session.stop(); voiceButton.text = "正在识别…"; return }
        }
        recognizer?.let { sr ->
            try { sr.stopListening() } catch (_: Exception) { }
            voiceButton.text = "正在识别…"
            return
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 9); return
        }
        val key = try { SpeechReader.recognizeKey(DeviceRuntime.store) } catch (_: Exception) { "" }
        if (key.isNotEmpty()) {
            val session = VoiceCapture.Session(key,
                onState = { state -> voiceButton.text = if (state == "recording") "停止并识别" else "正在识别…" },
                onResult = { text ->
                    capture = null; voiceButton.text = "语音输入 / 重录"
                    edit.setText(text); edit.setSelection(edit.text.length)
                },
                onError = { message ->
                    capture = null; voiceButton.text = "语音输入 / 重录"
                    android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
                    showKeyboard()
                })
            if (session.start()) {
                capture = session
                return
            }
            voiceButton.text = "语音输入 / 重录"
        }
        systemVoice()
    }

    private fun systemVoice() {
        val appCtx = applicationContext
        if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) {
            android.widget.Toast.makeText(this, "当前设备无内置语音转文字，请用遥控器或输入法输入；也可在家长后台配 DeepSeek 识别", android.widget.Toast.LENGTH_LONG).show()
            showKeyboard()
            return
        }
        releaseRecognizer()
        val sr = try { SpeechRecognizer.createSpeechRecognizer(appCtx) } catch (_: Exception) { null }
        if (sr == null) {
            android.widget.Toast.makeText(this, "系统语音识别不可用，请用遥控器或输入法输入", android.widget.Toast.LENGTH_LONG).show()
            showKeyboard()
            return
        }
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { voiceButton.text = "停止并识别" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { voiceButton.text = "正在识别…" }
            override fun onError(error: Int) {
                releaseRecognizer()
                voiceButton.text = "语音输入 / 重录"
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有听清，请再说一次"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限，请用输入法输入"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别网络异常，请重试"
                    else -> "当前设备语音识别不可用，请用遥控器或输入法输入"
                }
                android.widget.Toast.makeText(this@TvTextInputActivity, msg, android.widget.Toast.LENGTH_LONG).show()
                showKeyboard()
            }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                releaseRecognizer()
                voiceButton.text = "语音输入 / 重录"
                if (spoken.isBlank()) {
                    android.widget.Toast.makeText(this@TvTextInputActivity, "没有听清，请再说一次", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    edit.setText(spoken)
                    edit.setSelection(edit.text.length)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val spoken = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (spoken.isNotBlank()) {
                    edit.setText(spoken)
                    edit.setSelection(edit.text.length)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, this@TvTextInputActivity.intent.getStringExtra("language") ?: "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            voiceButton.text = "停止并识别"
            sr.startListening(recIntent)
        } catch (_: Exception) {
            releaseRecognizer()
            voiceButton.text = "语音输入 / 重录"
            android.widget.Toast.makeText(this, "无法启动系统语音识别，请用遥控器或输入法输入", android.widget.Toast.LENGTH_LONG).show()
            showKeyboard()
        }
    }

    private fun releaseRecognizer() {
        val sr = recognizer ?: return
        recognizer = null
        try { sr.cancel() } catch (_: Exception) { }
        try { sr.destroy() } catch (_: Exception) { }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 9) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) voice()
        else {
            android.widget.Toast.makeText(this, "未授予麦克风权限，请用遥控器或输入法输入", android.widget.Toast.LENGTH_LONG).show()
            showKeyboard()
        }
    }

    private fun finishWith(save: Boolean) {
        if (delivered) return
        delivered = true
        cancelled = !save
        AnswerInput.complete(requestId, if (save) JSONObject().put("text", edit.text.toString()) else null)
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("draft", edit.text.toString())
    }

    override fun onDestroy() {
        capture?.cancel(); capture = null
        releaseRecognizer()
        // 遥控器「返回键」退出时不算取消：把已输入的内容带回去，避免辛苦打的字白打（#64）
        if (!delivered && !isChangingConfigurations) {
            // 密码模式按返回键 = 取消，不能把半截密码当成解锁尝试提交
            if (passwordMode) AnswerInput.complete(requestId, null)
            else {
                val draft = if (::edit.isInitialized) edit.text.toString() else ""
                AnswerInput.complete(requestId, if (draft.isNotBlank()) JSONObject().put("text", draft) else null)
            }
        }
        super.onDestroy()
    }
}
