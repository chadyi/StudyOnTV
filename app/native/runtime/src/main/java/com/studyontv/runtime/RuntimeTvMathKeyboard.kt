package com.studyontv.runtime

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import java.util.Locale

/**
 * 电视端初中数学专用符号键盘（#256）：
 * - 纯遥控器方向键可达，免拉起覆盖全屏的系统输入法即可输入根号、分数、幂次、几何与不等式符号；
 * - 共享给 `:runtime`（`RuntimeTvTextInput`，热更立即覆盖 v0.7.8/v0.7.9）与宿主 `:app`（`TvTextInputActivity` / `GateOverlayInput`）；
 * - 零三方依赖，兼容 Android 5.0（API 21）及以上系统。
 */
object RuntimeTvMathKeyboard {

    data class KeySpec(
        val label: String,
        val insert: String = label,
        val cursorOffset: Int = 0
    )

    data class CategoryTab(
        val id: String,
        val title: String,
        val rows: List<List<KeySpec>>
    )

    data class EditState(
        val text: String,
        val selectionStart: Int,
        val selectionEnd: Int
    )

    data class Palette(
        val surface: Int,
        val surface2: Int,
        val fg: Int,
        val muted: Int,
        val focusStroke: Int,
        val activeTabBg: Int,
        val activeTabStroke: Int
    )

    class Deck(
        val toolbar: LinearLayout,
        val body: LinearLayout,
        val confirmButton: Button,
        val cancelButton: Button,
        val toggleButton: Button,
        val voiceButton: Button?,
        private val expandedGetter: () -> Boolean,
        private val expandedSetter: (Boolean, Boolean) -> Unit,
        private val firstKeyProvider: () -> View?
    ) {
        val isExpanded: Boolean get() = expandedGetter()
        fun firstKeyView(): View? = firstKeyProvider()
        fun setExpanded(expanded: Boolean, summonSystemKeyboard: Boolean = true) =
            expandedSetter(expanded, summonSystemKeyboard)
        fun collapseForSystemKeyboard() = expandedSetter(false, false)
    }

    val TABS: List<CategoryTab> = listOf(
        CategoryTab(
            id = "common",
            title = "常用",
            rows = listOf(
                listOf(
                    KeySpec("0"), KeySpec("1"), KeySpec("2"), KeySpec("3"), KeySpec("4"), KeySpec("5"),
                    KeySpec("6"), KeySpec("7"), KeySpec("8"), KeySpec("9"), KeySpec("."), KeySpec("-")
                ),
                listOf(
                    KeySpec("x"), KeySpec("y"), KeySpec("="), KeySpec("+"), KeySpec("×"), KeySpec("÷"),
                    KeySpec("/"), KeySpec("√()", "√()", -1), KeySpec("²"), KeySpec("³"), KeySpec(","), KeySpec("()", "()", -1)
                )
            )
        ),
        CategoryTab(
            id = "radical",
            title = "根式",
            rows = listOf(
                listOf(
                    KeySpec("√()", "√()", -1), KeySpec("∛()", "∛()", -1), KeySpec("∜()", "∜()", -1),
                    KeySpec("√2"), KeySpec("√3"), KeySpec("√5"), KeySpec("√6"), KeySpec("√7"), KeySpec("√10")
                ),
                listOf(
                    KeySpec("π"), KeySpec("∞"), KeySpec("≤"), KeySpec("≥"), KeySpec("≠"), KeySpec("±"),
                    KeySpec("×"), KeySpec("÷"), KeySpec("∠"), KeySpec("°"), KeySpec("()", "()", -1), KeySpec("[]", "[]", -1)
                )
            )
        ),
        CategoryTab(
            id = "fraction",
            title = "分数",
            rows = listOf(
                listOf(
                    KeySpec("a/b", "/"), KeySpec("1/2"), KeySpec("1/3"), KeySpec("2/3"), KeySpec("1/4"),
                    KeySpec("3/4"), KeySpec("1/5"), KeySpec("2/5"), KeySpec("1/6"), KeySpec("5/6")
                ),
                listOf(
                    KeySpec("1/8"), KeySpec("3/8"), KeySpec("%"), KeySpec("‰"), KeySpec(":"),
                    KeySpec("/"), KeySpec("()", "()", -1), KeySpec("[]", "[]", -1), KeySpec("+"), KeySpec("-")
                )
            )
        ),
        CategoryTab(
            id = "power",
            title = "幂次",
            rows = listOf(
                listOf(
                    KeySpec("²"), KeySpec("³"), KeySpec("⁴"), KeySpec("⁵"), KeySpec("ⁿ"), KeySpec("⁻¹"),
                    KeySpec("^"), KeySpec("x²"), KeySpec("x³"), KeySpec("xⁿ"), KeySpec("10²"), KeySpec("10³")
                ),
                listOf(
                    KeySpec("a"), KeySpec("b"), KeySpec("c"), KeySpec("k"), KeySpec("m"), KeySpec("n"),
                    KeySpec("x"), KeySpec("y"), KeySpec("z"), KeySpec(","), KeySpec("()", "()", -1), KeySpec("||", "||", -1)
                )
            )
        ),
        CategoryTab(
            id = "geometry",
            title = "几何",
            rows = listOf(
                listOf(
                    KeySpec("∠"), KeySpec("°"), KeySpec("′"), KeySpec("″"), KeySpec("△"), KeySpec("⊥"),
                    KeySpec("∥"), KeySpec("≌"), KeySpec("∽"), KeySpec("⊙"), KeySpec("⌒"), KeySpec("π")
                ),
                listOf(
                    KeySpec("∵"), KeySpec("∴"), KeySpec("A"), KeySpec("B"), KeySpec("C"), KeySpec("D"),
                    KeySpec("E"), KeySpec("F"), KeySpec("O"), KeySpec("α"), KeySpec("β"), KeySpec("θ")
                )
            )
        ),
        CategoryTab(
            id = "more",
            title = "更多",
            rows = listOf(
                listOf(
                    KeySpec("≤"), KeySpec("≥"), KeySpec("≠"), KeySpec("≈"), KeySpec("≡"), KeySpec("<"),
                    KeySpec(">"), KeySpec("±"), KeySpec("∞"), KeySpec("Δ"), KeySpec("⇒"), KeySpec("⇔")
                ),
                listOf(
                    KeySpec("cm"), KeySpec("cm²"), KeySpec("cm³"), KeySpec("m"), KeySpec("m²"), KeySpec("m³"),
                    KeySpec("km"), KeySpec("kg"), KeySpec("s"), KeySpec(";"), KeySpec("或"), KeySpec("且")
                )
            )
        )
    )

    private val MATH_SUBJECT_KEYWORDS = listOf(
        "数学", "math", "代数", "几何", "物理", "化学", "奥数", "口算", "算术", "计算"
    )

    private val MATH_SYMBOL_CHARS = setOf(
        '√', '∛', '∜', '²', '³', '⁴', '⁵', 'ⁿ', '°', '∠', 'π', '±',
        '×', '÷', '≤', '≥', '≠', '≈', '≡', '△', '⊥', '∥', '≌', '∽', '⊙', '∞', 'Δ'
    )

    private val MATH_LATEX_TOKENS = listOf(
        "\\sqrt", "\\frac", "\\angle", "\\circ", "\\times", "\\div", "\\pm", "\\le", "\\ge", "\\neq"
    )

    private val MATH_PROMPT_KEYWORDS = listOf(
        "方程", "不等式", "化简", "因式分解", "求值", "解得", "求x", "求 x",
        "根号", "平方根", "立方根", "算术平方根", "平方", "立方", "绝对值",
        "代数式", "多项式", "函数", "抛物线", "勾股", "三角形", "四边形",
        "半径", "直径", "周长", "面积", "体积", "度数", "余角", "补角",
        "相似", "全等", "分式", "科学记数法", "有理数", "无理数", "实数",
        "计算：", "计算:", "等于多少", "结果是"
    )

    private val EQUATION_RE = Regex("[a-zA-Z0-9)\\]]\\s*=\\s*[-+]?[a-zA-Z0-9(√]")
    private val ARITHMETIC_RE = Regex("\\d+\\s*[+\\-*/^]\\s*\\d+")

    fun looksLikeMathPrompt(prompt: String, subject: String = ""): Boolean {
        val subj = subject.trim().lowercase(Locale.ROOT)
        if (subj.isNotEmpty() && MATH_SUBJECT_KEYWORDS.any { subj.contains(it) }) return true
        val p = prompt.trim()
        if (p.isEmpty()) return false
        for (ch in p) {
            if (ch in MATH_SYMBOL_CHARS) return true
        }
        if (p.indexOf('$') >= 0 && p.indexOf('$', p.indexOf('$') + 1) > p.indexOf('$')) return true
        val lower = p.lowercase(Locale.ROOT)
        if (MATH_LATEX_TOKENS.any { lower.contains(it) }) return true
        if (MATH_PROMPT_KEYWORDS.any { p.contains(it) }) return true
        return EQUATION_RE.containsMatchIn(p) || ARITHMETIC_RE.containsMatchIn(p)
    }

    fun applyInsert(state: EditState, key: KeySpec): EditState {
        val text = state.text
        val start = minOf(state.selectionStart, state.selectionEnd).coerceIn(0, text.length)
        val end = maxOf(state.selectionStart, state.selectionEnd).coerceIn(start, text.length)
        val nextText = StringBuilder(text.length + key.insert.length)
            .append(text, 0, start)
            .append(key.insert)
            .append(text, end, text.length)
            .toString()
        val nextPos = (start + key.insert.length + key.cursorOffset).coerceIn(0, nextText.length)
        return EditState(nextText, nextPos, nextPos)
    }

    fun applyBackspace(state: EditState): EditState {
        val text = state.text
        val start = minOf(state.selectionStart, state.selectionEnd).coerceIn(0, text.length)
        val end = maxOf(state.selectionStart, state.selectionEnd).coerceIn(start, text.length)
        if (start != end) {
            val nextText = text.removeRange(start, end)
            return EditState(nextText, start, start)
        }
        if (start <= 0) return EditState(text, 0, 0)
        val deleteFrom = if (start >= 2 && Character.isLowSurrogate(text[start - 1]) && Character.isHighSurrogate(text[start - 2])) {
            start - 2
        } else {
            start - 1
        }
        val nextText = text.removeRange(deleteFrom, start)
        return EditState(nextText, deleteFrom, deleteFrom)
    }

    fun applyMoveCursor(state: EditState, delta: Int): EditState {
        val text = state.text
        val base = if (delta < 0) {
            minOf(state.selectionStart, state.selectionEnd)
        } else {
            maxOf(state.selectionStart, state.selectionEnd)
        }.coerceIn(0, text.length)
        if (delta == 0) return EditState(text, base, base)
        var pos = base
        if (delta < 0) {
            var steps = -delta
            while (steps > 0 && pos > 0) {
                pos = if (pos >= 2 && Character.isLowSurrogate(text[pos - 1]) && Character.isHighSurrogate(text[pos - 2])) {
                    pos - 2
                } else {
                    pos - 1
                }
                steps--
            }
        } else {
            var steps = delta
            while (steps > 0 && pos < text.length) {
                pos = if (pos + 2 <= text.length && Character.isHighSurrogate(text[pos]) && Character.isLowSurrogate(text[pos + 1])) {
                    pos + 2
                } else {
                    pos + 1
                }
                steps--
            }
        }
        return EditState(text, pos, pos)
    }

    fun palette(dark: Boolean): Palette = if (dark) {
        Palette(
            surface = 0xFF222222.toInt(),
            surface2 = 0xFF2E2E2E.toInt(),
            fg = 0xFFE8E8E8.toInt(),
            muted = 0xFFA3A3A3.toInt(),
            focusStroke = 0xCBE5E5E5.toInt(),
            activeTabBg = 0xFF383838.toInt(),
            activeTabStroke = 0x99E5E5E5.toInt()
        )
    } else {
        Palette(
            surface = 0xFFFFFFFF.toInt(),
            surface2 = 0xFFE8E8E8.toInt(),
            fg = 0xFF1E1E1E.toInt(),
            muted = 0xFF666666.toInt(),
            focusStroke = 0xA01E1E1E.toInt(),
            activeTabBg = 0xFFDCDCDC.toInt(),
            activeTabStroke = 0x801E1E1E.toInt()
        )
    }

    /**
     * 焦点在下方数学键盘按钮上时仍绘制一条静态竖线光标，方便孩子看清当前插入位置（例如 `√(|)` 内外）。
     */
    class CaretEditText(context: Context, caretColor: Int) : EditText(context) {
        private val caretPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = caretColor
            strokeWidth = (2f * context.resources.displayMetrics.density).coerceAtLeast(2f)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (isFocused) return
            val layout = layout ?: return
            val len = text?.length ?: 0
            val pos = selectionStart.coerceIn(0, len)
            val line = layout.getLineForOffset(pos)
            val rawX = totalPaddingLeft + layout.getPrimaryHorizontal(pos) - scrollX
            val minX = totalPaddingLeft.toFloat()
            val maxX = (width - totalPaddingRight).toFloat().coerceAtLeast(minX)
            val x = rawX.coerceIn(minX, maxX)
            val top = (totalPaddingTop + layout.getLineTop(line) - scrollY).toFloat()
            val bottom = (totalPaddingTop + layout.getLineBottom(line) - scrollY).toFloat()
            if (bottom > top) {
                canvas.drawLine(x, top + 2f, x, bottom - 2f, caretPaint)
            }
        }
    }

    private fun dp(context: Context, v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun shape(context: Context, color: Int, radiusDp: Int, strokeDp: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(context, radiusDp).toFloat()
            if (strokeDp > 0) setStroke(dp(context, strokeDp), strokeColor)
        }

    private fun styleButton(
        btn: Button,
        p: Palette,
        normalBg: Int,
        radiusDp: Int,
        normalStrokeDp: Int = 0,
        normalStrokeColor: Int = 0
    ) {
        val ctx = btn.context
        btn.isAllCaps = false
        btn.isFocusable = true
        btn.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= 21) {
            btn.elevation = 0f
            btn.stateListAnimator = null
            btn.backgroundTintList = null
        }
        btn.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(ctx, p.surface2, radiusDp, 2, p.focusStroke))
            addState(intArrayOf(android.R.attr.state_pressed), shape(ctx, p.surface2, radiusDp, 2, p.muted))
            addState(intArrayOf(), shape(ctx, normalBg, radiusDp, normalStrokeDp, normalStrokeColor))
        }
        btn.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(p.fg, p.fg)))
    }

    private fun readState(edit: EditText): EditState {
        val raw = edit.text?.toString().orEmpty()
        val s = if (edit.selectionStart >= 0) edit.selectionStart else raw.length
        val e = if (edit.selectionEnd >= 0) edit.selectionEnd else s
        return EditState(raw, s, e)
    }

    private fun writeState(edit: EditText, next: EditState) {
        val editable = edit.text
        if (editable != null) {
            editable.replace(0, editable.length, next.text)
        } else {
            edit.setText(next.text)
        }
        val pos = next.selectionStart.coerceIn(0, edit.text?.length ?: 0)
        try { edit.setSelection(pos) } catch (_: Exception) { }
        edit.invalidate()
    }

    private fun hideSoftInput(edit: EditText) {
        if (Build.VERSION.SDK_INT >= 21) edit.showSoftInputOnFocus = false
        val imm = edit.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        val token = edit.windowToken ?: return
        try { imm.hideSoftInputFromWindow(token, 0) } catch (_: Exception) { }
    }

    fun buildDeck(
        context: Context,
        edit: EditText,
        dark: Boolean,
        confirmLabel: String,
        onConfirm: () -> Unit,
        onCancel: () -> Unit,
        onSystemKeyboard: () -> Unit,
        onVoice: (() -> Unit)? = null,
        highlightMathToggle: Boolean = false,
        onClear: (() -> Unit)? = null
    ): Deck {
        val p = palette(dark)
        val expandedRef = booleanArrayOf(false)
        val firstKeyHolder = arrayOfNulls<View>(1)

        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val toolH = dp(context, 44)
        val toolGap = dp(context, 6)
        fun makeToolButton(label: String, primary: Boolean = false, action: () -> Unit): Button {
            val btn = Button(context).apply {
                text = label
                textSize = 16f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                minWidth = 0; minimumWidth = 0
                minHeight = toolH; minimumHeight = toolH
                setPadding(dp(context, 18), 0, dp(context, 18), 0)
                setOnClickListener { action() }
            }
            styleButton(
                btn,
                p,
                normalBg = if (primary) p.activeTabBg else p.surface,
                radiusDp = 12,
                normalStrokeDp = if (primary) 1 else 0,
                normalStrokeColor = if (primary) p.activeTabStroke else 0
            )
            toolbar.addView(
                btn,
                LinearLayout.LayoutParams(-2, toolH).apply {
                    leftMargin = toolGap
                    rightMargin = toolGap
                }
            )
            return btn
        }

        val confirmBtn = makeToolButton(confirmLabel, primary = true) { onConfirm() }

        // 不用函数内 lateinit var：避免 Kotlin 2.0 生成 Ref$ObjectRef 在部分 Android 10 ART 上触发 VerifyError。
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            visibility = View.GONE
        }
        val toggleBtnHolder = arrayOfNulls<Button>(1)

        fun applyToggleStyle(btn: Button, expanded: Boolean) {
            val emphasized = expanded || highlightMathToggle
            btn.text = if (expanded) "系统键盘" else "数学符号"
            styleButton(
                btn,
                p,
                normalBg = if (expanded) p.activeTabBg else p.surface,
                radiusDp = 12,
                normalStrokeDp = if (emphasized) 1 else 0,
                normalStrokeColor = if (emphasized) p.activeTabStroke else 0
            )
        }

        fun setExpandedInternal(expanded: Boolean, summonSystemKeyboard: Boolean) {
            expandedRef[0] = expanded
            body.visibility = if (expanded) View.VISIBLE else View.GONE
            toggleBtnHolder[0]?.let { applyToggleStyle(it, expanded) }
            if (expanded) {
                hideSoftInput(edit)
                firstKeyHolder[0]?.requestFocus()
            } else {
                if (Build.VERSION.SDK_INT >= 21) edit.showSoftInputOnFocus = true
                if (summonSystemKeyboard) {
                    onSystemKeyboard()
                }
            }
        }

        val toggleBtn = makeToolButton("数学符号") {
            setExpandedInternal(!expandedRef[0], summonSystemKeyboard = true)
        }
        toggleBtnHolder[0] = toggleBtn
        applyToggleStyle(toggleBtn, false)

        val voiceBtn = if (onVoice != null) {
            makeToolButton("语音输入") {
                if (expandedRef[0]) setExpandedInternal(false, summonSystemKeyboard = false)
                onVoice()
            }
        } else null

        makeToolButton("清空") {
            if (expandedRef[0]) hideSoftInput(edit)
            if (onClear != null) onClear() else writeState(edit, EditState("", 0, 0))
        }

        val cancelBtn = makeToolButton("取消") { onCancel() }

        val leftCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(context, p.surface, 14)
            setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10))
        }
        val tabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val gridBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        leftCard.addView(tabsRow, LinearLayout.LayoutParams(-1, -2))
        leftCard.addView(gridBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) })

        val tabButtons = ArrayList<Button>(TABS.size)

        fun renderTab(selectedIndex: Int) {
            for (i in tabButtons.indices) {
                val active = i == selectedIndex
                styleButton(
                    tabButtons[i],
                    p,
                    normalBg = if (active) p.activeTabBg else p.surface,
                    radiusDp = 10,
                    normalStrokeDp = if (active) 1 else 0,
                    normalStrokeColor = if (active) p.activeTabStroke else 0
                )
            }
            gridBox.removeAllViews()
            firstKeyHolder[0] = null
            val tab = TABS[selectedIndex.coerceIn(0, TABS.lastIndex)]
            val keyH = dp(context, 44)
            val keyMargin = dp(context, 2)
            for (rowIdx in tab.rows.indices) {
                val rowSpecs = tab.rows[rowIdx]
                val rowLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                for (key in rowSpecs) {
                    val keyBtn = Button(context).apply {
                        text = key.label
                        textSize = if (key.label.length >= 3) 14f else 17f
                        isSingleLine = true
                        minWidth = 0; minimumWidth = 0
                        minHeight = keyH; minimumHeight = keyH
                        setPadding(dp(context, 2), 0, dp(context, 2), 0)
                        setOnClickListener {
                            hideSoftInput(edit)
                            writeState(edit, applyInsert(readState(edit), key))
                        }
                    }
                    styleButton(keyBtn, p, p.surface2, 10)
                    if (firstKeyHolder[0] == null) firstKeyHolder[0] = keyBtn
                    val lp = LinearLayout.LayoutParams(0, keyH, 1f).apply {
                        leftMargin = keyMargin
                        rightMargin = keyMargin
                    }
                    rowLayout.addView(keyBtn, lp)
                }
                val rowLp = LinearLayout.LayoutParams(-1, -2).apply {
                    if (rowIdx > 0) topMargin = dp(context, 6)
                }
                gridBox.addView(rowLayout, rowLp)
            }
        }

        val tabH = dp(context, 36)
        for (i in TABS.indices) {
            val tab = TABS[i]
            val idx = i
            val btn = Button(context).apply {
                text = tab.title
                textSize = 15f
                isSingleLine = true
                minWidth = 0; minimumWidth = 0
                minHeight = tabH; minimumHeight = tabH
                setPadding(dp(context, 8), 0, dp(context, 8), 0)
                setOnClickListener { renderTab(idx) }
            }
            tabButtons.add(btn)
            tabsRow.addView(
                btn,
                LinearLayout.LayoutParams(0, tabH, 1f).apply {
                    leftMargin = dp(context, 2)
                    rightMargin = dp(context, 2)
                }
            )
        }
        renderTab(0)

        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val cursorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun makeEditKey(label: String, action: () -> Unit): Button = Button(context).apply {
            text = label
            textSize = 16f
            isSingleLine = true
            minWidth = 0; minimumWidth = 0
            minHeight = dp(context, 44); minimumHeight = dp(context, 44)
            setPadding(dp(context, 6), 0, dp(context, 6), 0)
            setOnClickListener {
                hideSoftInput(edit)
                action()
            }
            styleButton(this, p, p.surface, 12)
        }
        cursorRow.addView(
            makeEditKey("←") { writeState(edit, applyMoveCursor(readState(edit), -1)) },
            LinearLayout.LayoutParams(0, dp(context, 44), 1f).apply { rightMargin = dp(context, 4) }
        )
        cursorRow.addView(
            makeEditKey("→") { writeState(edit, applyMoveCursor(readState(edit), 1)) },
            LinearLayout.LayoutParams(0, dp(context, 44), 1f).apply { leftMargin = dp(context, 4) }
        )
        val backspaceBtn = makeEditKey("删除") { writeState(edit, applyBackspace(readState(edit))) }
        rightCol.addView(cursorRow, LinearLayout.LayoutParams(-1, -2))
        rightCol.addView(backspaceBtn, LinearLayout.LayoutParams(-1, dp(context, 46)).apply { topMargin = dp(context, 8) })

        body.addView(leftCard, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(rightCol, LinearLayout.LayoutParams(dp(context, 114), -2).apply { leftMargin = dp(context, 10) })

        return Deck(
            toolbar = toolbar,
            body = body,
            confirmButton = confirmBtn,
            cancelButton = cancelBtn,
            toggleButton = toggleBtn,
            voiceButton = voiceBtn,
            expandedGetter = { expandedRef[0] },
            expandedSetter = { exp, summon -> setExpandedInternal(exp, summon) },
            firstKeyProvider = { firstKeyHolder[0] }
        )
    }
}
