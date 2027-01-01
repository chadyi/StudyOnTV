package com.studyontv.tv

import android.accessibilityservice.AccessibilityService
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.OsBootloaderControl
import com.studyontv.host.OsKernel
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

/**
 * 宿主操作系统内核句柄实现：向软件本体暴露真实 Context、存活的系统服务实例、占位 Activity 启动与引导器控制。
 */
internal class OsKernelImpl(ctx: Context) : OsKernel {
    override val appContext: Context = ctx.applicationContext ?: ctx
    override val bridge: HostBridge = RuntimeHostBridge(appContext)
    override val env: HostEnv = bridge.env
    override val bootloader: OsBootloaderControl = OsBootloaderControlImpl(appContext)

    override fun hostResId(type: String, name: String): Int = try {
        appContext.resources.getIdentifier(name, type, appContext.packageName)
    } catch (_: Throwable) {
        0
    }

    override fun fileProviderAuthority(): String = "${appContext.packageName}.apk"

    override fun componentClass(slot: String): Class<*>? = when (slot) {
        "main" -> MainActivity::class.java
        "gate" -> GateActivity::class.java
        "update" -> UpdateActivity::class.java
        "onboarding" -> OnboardingActivity::class.java
        "parent" -> ParentActivity::class.java
        "video" -> EducationalVideoActivity::class.java
        "proxy" -> ProxyActivity::class.java
        "translucent" -> TranslucentProxyActivity::class.java
        "gate_service" -> GateService::class.java
        "accessibility" -> WatchAccessibilityService::class.java
        "revival" -> RevivalListener::class.java
        "watchdog" -> Watchdog::class.java
        "boot_receiver" -> BootReceiver::class.java
        "install_receiver" -> UpdateInstallReceiver::class.java
        "uninstall_guard" -> UninstallGuard::class.java
        "home" -> try { Class.forName("com.studyontv.tv.HomeActivity") } catch (_: Throwable) { null }
        else -> null
    }

    override fun openProxyActivity(slot: String, extras: Bundle, translucent: Boolean, flags: Int): Boolean {
        val clean = slot.trim()
        if (clean.isEmpty()) return false
        return try {
            val target = if (translucent) TranslucentProxyActivity::class.java else ProxyActivity::class.java
            val intent = Intent(appContext, target)
                .putExtra(ProxyActivity.EXTRA_SLOT, clean)
                .putExtras(extras)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or flags)
            appContext.startActivity(intent)
            true
        } catch (e: Throwable) {
            Diag.warn("OsKernel", "openProxyActivity($clean) failed: ${e.javaClass.simpleName}")
            false
        }
    }

    override fun activeAccessibilityService(): AccessibilityService? = a11yRef?.get()
    override fun activeGateService(): Service? = gateServiceRef?.get()

    override fun log(level: String, tag: String, message: String) {
        bridge.log(level, tag, message)
    }

    companion object {
        @Volatile private var a11yRef: WeakReference<AccessibilityService>? = null
        @Volatile private var gateServiceRef: WeakReference<Service>? = null

        fun registerAccessibilityService(service: AccessibilityService?) {
            a11yRef = service?.let { WeakReference(it) }
        }

        fun registerGateService(service: Service?) {
            gateServiceRef = service?.let { WeakReference(it) }
        }

        val CAPABILITIES: Set<String> = setOf(
            "os_kernel_v1",
            "activity_delegate",
            "service_delegate",
            "accessibility_delegate",
            "listener_delegate",
            "job_delegate",
            "broadcast_delegate",
            "proxy_activity",
            "translucent_proxy_activity",
            "bootloader_install",
            "bootloader_rollback",
            "process_restart",
            "gate_tick_observe",
            "open_upper_host_api",
            "export_provider_v2",
            "speech_media_delegate",
            "remote_key_delegate",
            "remote_cap_adjust",
            "quota_control_bridge"
        )
    }
}

private class OsBootloaderControlImpl(private val appCtx: Context) : OsBootloaderControl {
    override fun statusJson(): String = try {
        RuntimeManager.status(appCtx).toString()
    } catch (_: Throwable) {
        "{}"
    }

    override fun activeAssetsDir(): File? = RuntimeManager.activeAssetsDir()

    override fun installPackage(
        apkFile: File,
        expectedSha256: String,
        source: String,
        applyMode: String
    ): String = try {
        RuntimeManager.installSignedRuntimeApk(appCtx, apkFile, expectedSha256, source, applyMode).toString()
    } catch (e: Throwable) {
        JSONObject()
            .put("ok", false)
            .put("error", (e.message ?: e.javaClass.simpleName).take(160))
            .toString()
    }

    override fun rollbackToBuiltin(): String = try {
        RuntimeManager.rollbackToBuiltin(appCtx).toString()
    } catch (e: Throwable) {
        JSONObject().put("ok", false).put("error", (e.message ?: e.javaClass.simpleName).take(160)).toString()
    }

    override fun requestProcessRestart(reason: String): Boolean = try {
        Diag.info("OsKernel", "process restart requested reason=$reason")
        GateService.scheduleRestart(appCtx, 800L)
        true
    } catch (_: Throwable) {
        false
    }

    override fun capabilities(): Set<String> = OsKernelImpl.CAPABILITIES
}
