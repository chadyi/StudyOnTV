package com.studyontv.tv

import android.content.Context
import com.studyontv.runtime.RuntimeMediaPause
import org.json.JSONObject

/**
 * 媒体暂停与可逆静音薄壳：全部状态机与厂商兼容逻辑均托管至 `:runtime`（[RuntimeMediaPause]），
 * 宿主仅保留调用入口与内置兜底，后续静音/焦点/音量曲线修复均可直接热更新。
 */
object MediaPause {
    internal fun nextHoldingAfterFocusChange(currentHolding: Boolean, focusChange: Int): Boolean =
        RuntimeMediaPause.nextHoldingAfterFocusChange(currentHolding, focusChange)

    internal fun <T : Any> requestFocusSlot(
        existing: T?,
        create: () -> T,
        request: (T) -> Boolean,
        abandon: (T) -> Unit = {}
    ): Pair<T?, Boolean> = RuntimeMediaPause.requestFocusSlot(existing, create, request, abandon)

    internal fun canAllowStreamMute(muteDenied: Boolean, originalVolume: Int, originalMuted: Boolean): Boolean =
        RuntimeMediaPause.canAllowStreamMute(muteDenied, originalVolume, originalMuted)

    internal fun computePreRestoreVolume(originallyMuted: Boolean, touched: Boolean, savedVolume: Int, current: Int): Int? =
        RuntimeMediaPause.computePreRestoreVolume(originallyMuted, touched, savedVolume, current)

    internal fun computePostUnmuteVolume(
        originallyMuted: Boolean,
        preWrote: Boolean,
        touched: Boolean,
        savedVolume: Int,
        userVolume: Int,
        nowVolume: Int
    ): Int? = RuntimeMediaPause.computePostUnmuteVolume(originallyMuted, preWrote, touched, savedVolume, userVolume, nowVolume)

    internal fun ownerIdOf(context: Context, scope: String = ""): String {
        val base = "${context.javaClass.name}@${System.identityHashCode(context)}"
        return if (scope.isEmpty()) base else "$base#$scope"
    }

    private fun callRuntime(action: String, payload: JSONObject = JSONObject()): JSONObject? {
        val raw = try {
            RuntimeManager.withFallback { it.handleBridge(action, payload.toString()) }
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            JSONObject(raw).takeIf { it.optBoolean("handled") }
        } catch (_: Exception) {
            null
        }
    }

    private fun snapshot(): JSONObject = callRuntime("media_pause_state") ?: RuntimeMediaPause.stateJson(null)

    val active: Boolean get() = snapshot().optBoolean("active")
    val ownerCount: Int get() = snapshot().optInt("ownerCount")
    val levelMuted: Boolean get() = snapshot().optBoolean("levelMuted")
    val writeCount: Int get() = snapshot().optInt("writeCount")
    val lastPauseAt: Long get() = snapshot().optLong("lastPauseAt")
    val lastPauseHadAudio: Boolean get() = snapshot().optBoolean("lastPauseHadAudio")
    val lastReleaseAt: Long get() = snapshot().optLong("lastReleaseAt")

    fun targetMusicVolumeRatio(context: Context): Float? {
        val obj = callRuntime("media_pause_state")
        if (obj != null) {
            return if (obj.has("targetMusicVolumeRatio")) obj.optDouble("targetMusicVolumeRatio").toFloat() else null
        }
        return RuntimeMediaPause.targetMusicVolumeRatio(context)
    }

    fun pause(context: Context, scope: String = "") {
        val id = ownerIdOf(context, scope)
        if (callRuntime("media_pause_pause", JSONObject().put("ownerId", id)) == null) {
            RuntimeMediaPause.pause(context, id)
        }
    }

    fun enforce(context: Context) {
        if (callRuntime("media_pause_enforce") == null) {
            RuntimeMediaPause.enforce(context)
        }
    }

    fun recover(context: Context) {
        if (callRuntime("media_pause_recover") == null) {
            RuntimeMediaPause.recover(context)
        }
    }

    fun releaseAll(context: Context) {
        if (callRuntime("media_pause_release_all") == null) {
            RuntimeMediaPause.releaseAll(context)
        }
    }

    fun release(context: Context, scope: String = "") {
        val id = ownerIdOf(context, scope)
        if (callRuntime("media_pause_release", JSONObject().put("ownerId", id)) == null) {
            RuntimeMediaPause.release(context, id)
        }
    }
}
