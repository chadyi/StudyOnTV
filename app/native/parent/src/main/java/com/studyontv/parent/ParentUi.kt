package com.studyontv.parent

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 轻量级纯代码 UI 主题与组件工厂（零第三方 UI 库依赖，完整适配浅色/深色系统主题）。
 */
object ParentUi {
    data class Palette(
        val isDark: Boolean,
        val bg: Int,
        val surface: Int,
        val surfaceAlt: Int,
        val border: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val textMuted: Int,
        val accent: Int,
        val primaryFg: Int,
        val accentSoft: Int,
        val accentText: Int,
        val green: Int,
        val greenSoft: Int,
        val amber: Int,
        val amberSoft: Int,
        val red: Int,
        val redSoft: Int
    )

    /** 配色与 parent-ui/src/theme.css 保持一致：纯中性灰阶承载骨架，主操作采用单色高对比，彩色仅留给语义状态。 */
    fun palette(context: Context): Palette {
        val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val dark = nightMode == Configuration.UI_MODE_NIGHT_YES
        return if (dark) {
            Palette(
                isDark = true,
                bg = Color.parseColor("#0A0A0A"),
                surface = Color.parseColor("#171717"),
                surfaceAlt = Color.parseColor("#262626"),
                border = Color.argb(22, 255, 255, 255),
                textPrimary = Color.parseColor("#FAFAFA"),
                textSecondary = Color.parseColor("#ACACAC"),
                textMuted = Color.parseColor("#8F8F8F"),
                accent = Color.parseColor("#E5E5E5"),
                primaryFg = Color.parseColor("#171717"),
                accentSoft = Color.parseColor("#262626"),
                accentText = Color.parseColor("#FAFAFA"),
                green = Color.parseColor("#86EFAC"),
                greenSoft = Color.parseColor("#132A1C"),
                amber = Color.parseColor("#EAB308"),
                amberSoft = Color.parseColor("#2B2108"),
                red = Color.parseColor("#FF6568"),
                redSoft = Color.parseColor("#331315")
            )
        } else {
            Palette(
                isDark = false,
                bg = Color.parseColor("#F5F5F5"),
                surface = Color.parseColor("#FFFFFF"),
                surfaceAlt = Color.parseColor("#ECECEC"),
                border = Color.parseColor("#E5E5E5"),
                textPrimary = Color.parseColor("#0A0A0A"),
                textSecondary = Color.parseColor("#525252"),
                textMuted = Color.parseColor("#696969"),
                accent = Color.parseColor("#171717"),
                primaryFg = Color.parseColor("#FAFAFA"),
                accentSoft = Color.parseColor("#EAEAEA"),
                accentText = Color.parseColor("#171717"),
                green = Color.parseColor("#147638"),
                greenSoft = Color.parseColor("#E9F7EE"),
                amber = Color.parseColor("#A16207"),
                amberSoft = Color.parseColor("#FEF9E7"),
                red = Color.parseColor("#E40014"),
                redSoft = Color.parseColor("#FEECEC")
            )
        }
    }

    @Suppress("DEPRECATION")
    fun applySystemBars(activity: Activity, p: Palette) {
        activity.window.statusBarColor = p.bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            activity.window.navigationBarColor = p.bg
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val decor = activity.window.decorView
            var flags = decor.systemUiVisibility
            flags = if (p.isDark) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags = if (p.isDark) {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                } else {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
            }
            decor.systemUiVisibility = flags
        }
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun roundedBg(
        context: Context,
        fillColor: Int,
        radiusDp: Int = 14,
        strokeColor: Int? = null,
        strokeWidthDp: Int = 1,
        clickable: Boolean = false
    ): Drawable {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(dp(context, strokeWidthDp).coerceAtLeast(1), strokeColor)
            }
        }
        return if (clickable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val rippleColor = Color.argb(30, 128, 138, 156)
            RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null)
        } else {
            shape
        }
    }

    fun card(context: Context, p: Palette, paddingDp: Int = 16): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, paddingDp)
            setPadding(pad, pad, pad, pad)
            background = roundedBg(context, p.surface, radiusDp = 16, strokeColor = if (p.isDark) p.border else null)
        }

    fun groupedContainer(context: Context, p: Palette): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(context, p.surface, radiusDp = 16, strokeColor = if (p.isDark) p.border else null)
        }

    fun statusDot(context: Context, color: Int, sizeDp: Int = 8): View =
        View(context).apply {
            val sz = dp(context, sizeDp)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
        }

    fun hairline(context: Context, p: Palette, insetStartDp: Int = 0): View =
        View(context).apply {
            setBackgroundColor(p.border)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                if (insetStartDp > 0) marginStart = dp(context, insetStartDp)
            }
        }

    fun circleBackButton(context: Context, p: Palette, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = "‹"
            textSize = 22f
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            includeFontPadding = false
            val sz = dp(context, 36)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            background = roundedBg(context, p.surfaceAlt, radiusDp = 99, clickable = true)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    fun primaryButton(context: Context, p: Palette, text: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.primaryFg)
            gravity = Gravity.CENTER
            val ph = dp(context, 16)
            val pv = dp(context, 10)
            setPadding(ph, pv, ph, pv)
            background = roundedBg(context, p.accent, radiusDp = 10, clickable = true)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    fun secondaryButton(context: Context, p: Palette, text: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textPrimary)
            gravity = Gravity.CENTER
            val ph = dp(context, 12)
            val pv = dp(context, 10)
            setPadding(ph, pv, ph, pv)
            background = roundedBg(
                context,
                p.surface,
                radiusDp = 10,
                strokeColor = if (p.isDark) p.border else null,
                clickable = true
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    fun tintedButton(
        context: Context,
        fillColor: Int,
        textColor: Int,
        text: String,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        this.text = text
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(textColor)
        gravity = Gravity.CENTER
        val ph = dp(context, 12)
        val pv = dp(context, 10)
        setPadding(ph, pv, ph, pv)
        background = roundedBg(context, fillColor, radiusDp = 10, clickable = true)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun badge(context: Context, text: String, bgColor: Int, textColor: Int): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textColor)
            val ph = dp(context, 8)
            val pv = dp(context, 3)
            setPadding(ph, pv, ph, pv)
            background = roundedBg(context, bgColor, radiusDp = 99)
        }

    fun sectionTitle(context: Context, p: Palette, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textMuted)
            val top = dp(context, 14)
            val bottom = dp(context, 8)
            setPadding(dp(context, 2), top, dp(context, 2), bottom)
        }

    fun spacer(context: Context, heightDp: Int = 10, widthDp: Int = 0): View =
        View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                if (widthDp > 0) dp(context, widthDp) else ViewGroup.LayoutParams.MATCH_PARENT,
                if (heightDp > 0) dp(context, heightDp) else 1
            )
        }

    fun copyToClipboard(context: Context, label: String, text: String, toastMsg: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
    }
}
