package com.studyontv.tv

import android.content.Context
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv

/** 宿主向热更内核暴露的薄能力桥接实现：仅转发安全原子动作，不含业务策略。 */
internal class RuntimeHostBridge(private val appCtx: Context) : HostBridge {
    override val env: HostEnv = HostEnv(
        flavor = BuildConfig.FLAVOR,
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        localOnly = LocalOnlyGuard.enabled,
        debug = BuildConfig.DEBUG
    )

    override fun log(level: String, tag: String, message: String) {
        when (level.lowercase(java.util.Locale.US)) {
            "error" -> Diag.error(tag, message)
            "warn" -> Diag.warn(tag, message)
            else -> Diag.info(tag, message)
        }
    }

    override fun configJson(): String = try {
        DeviceRuntime.store.config().toString()
    } catch (_: Throwable) {
        "{}"
    }

    override fun isTv(): Boolean = try {
        DeviceBridge.isTv(appCtx)
    } catch (_: Throwable) {
        BuildConfig.FLAVOR == "tv"
    }

    override fun showGate(reason: String): Boolean = WatchAccessibilityService.showGate(reason)

    override fun hideGates() = GateService.hideGates()

    override fun refreshGateNow() = GateService.refreshNow()
}
