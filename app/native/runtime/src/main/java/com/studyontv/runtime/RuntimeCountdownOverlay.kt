package com.studyontv.runtime

import android.app.Service
import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import org.json.JSONObject
import java.lang.reflect.Field
import kotlin.math.abs

/**
 * 倒计时角标扩展策略与窗口透明度/穿透同步：
 * - `ext.countdownShowLastMinutes`：0 表示全程显示，1..60 表示仅在剩余时长不超过 N 分钟时显示；
 * - `ext.countdownOpacity`：25..100（默认 75），Android 12+ 自动夹紧到系统允许触摸穿透的最大不透明度，
 *   确保鼠标点击与触摸事件穿透角标落到底层视频或按钮上，同时让已安装的旧主包无需重装即可生效。
 */
object RuntimeCountdownOverlay {
    const val DEFAULT_OPACITY_PERCENT = 75
    const val MIN_OPACITY_PERCENT = 25
    const val MAX_OPACITY_PERCENT = 100
    const val MAX_SHOW_LAST_MINUTES = 60
    const val ANDROID_S_TOUCH_FALLBACK_ALPHA = 0.8f

    data class Prefs(
        val showLastMinutes: Int = 0,
        val opacityPercent: Int = DEFAULT_OPACITY_PERCENT
    )

    private class OverlayFieldCache(
        val countdownClass: Class<*>,
        val attachedField: Field,
        val viewField: Field,
        val paramsField: Field,
        val managerField: Field
    )

    @Volatile private var serviceDelegateField: Field? = null
    @Volatile private var serviceDelegateClass: Class<*>? = null
    @Volatile private var overlayCache: OverlayFieldCache? = null

    fun parsePrefs(configJson: String?): Prefs {
        if (configJson.isNullOrEmpty()) return Prefs()
        return try {
            val ext = JSONObject(configJson).optJSONObject("ext") ?: return Prefs()
            val rawLast = if (ext.has("countdownShowLastMinutes")) ext.optInt("countdownShowLastMinutes", 0) else 0
            val rawOpacity = if (ext.has("countdownOpacity")) {
                ext.optInt("countdownOpacity", DEFAULT_OPACITY_PERCENT)
            } else {
                DEFAULT_OPACITY_PERCENT
            }
            Prefs(
                showLastMinutes = rawLast.coerceIn(0, MAX_SHOW_LAST_MINUTES),
                opacityPercent = rawOpacity.coerceIn(MIN_OPACITY_PERCENT, MAX_OPACITY_PERCENT)
            )
        } catch (_: Throwable) {
            Prefs()
        }
    }

    fun shouldShowForRemainingSeconds(secondsLeft: Long, showLastMinutes: Int): Boolean {
        if (secondsLeft <= 0L) return false
        val limit = showLastMinutes.coerceIn(0, MAX_SHOW_LAST_MINUTES)
        return limit <= 0 || secondsLeft <= limit.toLong() * 60L
    }

    fun resolveWindowAlpha(
        opacityPercent: Int,
        sdkInt: Int = Build.VERSION.SDK_INT,
        maxObscuringOpacity: Float = ANDROID_S_TOUCH_FALLBACK_ALPHA
    ): Float {
        val requested = opacityPercent.coerceIn(MIN_OPACITY_PERCENT, MAX_OPACITY_PERCENT) / 100f
        if (sdkInt >= Build.VERSION_CODES.S) {
            val safeCap = if (maxObscuringOpacity.isFinite() && maxObscuringOpacity > 0f) {
                maxObscuringOpacity.coerceIn(MIN_OPACITY_PERCENT / 100f, ANDROID_S_TOUCH_FALLBACK_ALPHA)
            } else {
                ANDROID_S_TOUCH_FALLBACK_ALPHA
            }
            return minOf(requested, safeCap)
        }
        return requested
    }

    fun queryMaxTouchOpacity(context: Context): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 1f
        return try {
            val im = context.getSystemService(Context.INPUT_SERVICE) as? InputManager
            val value = im?.maximumObscuringOpacityForTouch ?: ANDROID_S_TOUCH_FALLBACK_ALPHA
            if (value.isFinite() && value > 0f) value else ANDROID_S_TOUCH_FALLBACK_ALPHA
        } catch (_: Throwable) {
            ANDROID_S_TOUCH_FALLBACK_ALPHA
        }
    }

    /**
     * 在主线程排一次紧跟宿主 `countdown.update()` 之后的窗口属性同步：
     * 宿主刚 addView 完成时 `params.alpha` 若仍为 1.0f（旧底座）或与最新配置不一致，立即 updateViewLayout 生效。
     */
    fun scheduleSyncOnGateService(service: Service?, opacityPercent: Int) {
        if (service == null) return
        val alpha = resolveWindowAlpha(opacityPercent, maxObscuringOpacity = queryMaxTouchOpacity(service))
        if (isAlreadyAligned(service, alpha)) return
        val mainLooper = try { Looper.getMainLooper() } catch (_: Throwable) { null } ?: return
        Handler(mainLooper).post {
            applyAlphaToGateService(service, alpha)
        }
    }

    fun isAlreadyAligned(service: Service, targetAlpha: Float): Boolean {
        val overlay = findInitializedCountdown(service) ?: return false
        val cache = resolveOverlayCache(overlay.javaClass) ?: return false
        return try {
            if (!cache.attachedField.getBoolean(overlay)) return false
            val params = cache.paramsField.get(overlay) as? WindowManager.LayoutParams ?: return false
            val needFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            (params.flags and needFlags) == needFlags && abs(params.alpha - targetAlpha) <= 0.005f
        } catch (_: Throwable) {
            false
        }
    }

    fun applyAlphaToGateService(service: Service, targetAlpha: Float): Boolean {
        val overlay = findInitializedCountdown(service) ?: return false
        val cache = resolveOverlayCache(overlay.javaClass) ?: return false
        return try {
            val attached = cache.attachedField.getBoolean(overlay)
            val view = cache.viewField.get(overlay) as? View
            val params = cache.paramsField.get(overlay) as? WindowManager.LayoutParams
            val manager = cache.managerField.get(overlay) as? WindowManager
            if (!attached || view == null || params == null || manager == null) return false
            val needFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            val flagsMissing = (params.flags and needFlags) != needFlags
            if (!flagsMissing && abs(params.alpha - targetAlpha) <= 0.005f) return true
            params.alpha = targetAlpha
            params.flags = params.flags or needFlags
            manager.updateViewLayout(view, params)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun findInitializedCountdown(service: Service): Any? {
        return try {
            val cls = service.javaClass
            val field = if (serviceDelegateClass === cls) {
                serviceDelegateField
            } else {
                val found = cls.declaredFields.firstOrNull { it.name == "countdown\$delegate" || it.name == "countdown" }
                    ?.apply { isAccessible = true }
                serviceDelegateField = found
                serviceDelegateClass = cls
                found
            } ?: return null
            val raw = field.get(service) ?: return null
            if (raw is Lazy<*>) {
                if (raw.isInitialized()) raw.value else null
            } else {
                raw
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveOverlayCache(cls: Class<*>): OverlayFieldCache? {
        overlayCache?.let { if (it.countdownClass === cls) return it }
        return try {
            val cache = OverlayFieldCache(
                countdownClass = cls,
                attachedField = cls.getDeclaredField("attached").apply { isAccessible = true },
                viewField = cls.getDeclaredField("view").apply { isAccessible = true },
                paramsField = cls.getDeclaredField("layoutParams").apply { isAccessible = true },
                managerField = cls.getDeclaredField("manager").apply { isAccessible = true }
            )
            overlayCache = cache
            cache
        } catch (_: Throwable) {
            null
        }
    }
}
