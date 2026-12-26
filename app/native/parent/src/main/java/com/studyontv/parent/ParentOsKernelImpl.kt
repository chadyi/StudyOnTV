package com.studyontv.parent

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.studyontv.parent.host.ParentBootloaderControl
import com.studyontv.parent.host.ParentHostBridge
import com.studyontv.parent.host.ParentHostEnv
import com.studyontv.parent.host.ParentOsKernel
import org.json.JSONObject
import java.io.File

/**
 * 家长端操作系统内核句柄实现：向 `:parent-runtime` 软件本体暴露真实 Context、占位壳、资源与引导器控制。
 */
internal class ParentOsKernelImpl(ctx: Context) : ParentOsKernel {
    override val appContext: Context = ctx.applicationContext ?: ctx
    override val bridge: ParentHostBridge = ParentHostBridgeImpl(appContext)
    override val env: ParentHostEnv = bridge.env
    override val bootloader: ParentBootloaderControl = ParentBootloaderControlImpl(appContext)

    override fun hostResId(type: String, name: String): Int = try {
        appContext.resources.getIdentifier(name, type, appContext.packageName)
    } catch (_: Throwable) {
        0
    }

    override fun fileProviderAuthority(): String = "${appContext.packageName}.apk"

    override fun componentClass(slot: String): Class<*>? = when (slot) {
        "home" -> ParentHomeActivity::class.java
        "console" -> DeviceConsoleActivity::class.java
        "adb_wizard" -> AdbWizardActivity::class.java
        "proxy" -> ParentProxyActivity::class.java
        else -> null
    }

    override fun openProxyActivity(slot: String, extras: Bundle, flags: Int): Boolean {
        val clean = slot.trim()
        if (clean.isEmpty()) return false
        return try {
            val intent = Intent(appContext, ParentProxyActivity::class.java)
                .putExtra(ParentProxyActivity.EXTRA_SLOT, clean)
                .putExtras(extras)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or flags)
            appContext.startActivity(intent)
            true
        } catch (e: Throwable) {
            ParentDiag.warn("ParentOsKernel", "openProxyActivity($clean) failed: ${e.javaClass.simpleName}")
            false
        }
    }

    override fun log(level: String, tag: String, message: String) {
        bridge.log(level, tag, message)
    }

    companion object {
        val CAPABILITIES: Set<String> = setOf(
            "parent_os_kernel_v1",
            "activity_delegate",
            "console_delegate",
            "adb_wizard_delegate",
            "proxy_activity",
            "bootloader_install",
            "bootloader_rollback",
            "open_upper_host_api",
            "export_provider_v2"
        )
    }
}

private class ParentBootloaderControlImpl(private val appCtx: Context) : ParentBootloaderControl {
    override fun statusJson(): String = try {
        ParentRuntimeManager.statusJson(appCtx).toString()
    } catch (_: Throwable) {
        "{}"
    }

    override fun activeAssetsDir(): File? = ParentRuntimeManager.activeAssetsDir()

    override fun installPackage(
        apkFile: File,
        expectedSha256: String,
        source: String,
        applyMode: String
    ): String = try {
        ParentRuntimeManager.installSignedRuntimeApk(appCtx, apkFile, expectedSha256, source, applyMode).toString()
    } catch (e: Throwable) {
        JSONObject()
            .put("ok", false)
            .put("error", (e.message ?: e.javaClass.simpleName).take(160))
            .toString()
    }

    override fun rollbackToBuiltin(): String = try {
        ParentRuntimeManager.rollbackToBuiltin(appCtx).toString()
    } catch (e: Throwable) {
        JSONObject()
            .put("ok", false)
            .put("error", (e.message ?: e.javaClass.simpleName).take(160))
            .toString()
    }

    override fun requestProcessRestart(reason: String): Boolean = try {
        ParentDiag.info("ParentOsKernel", "restart requested reason=$reason")
        val launch = Intent(appCtx, ParentHomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        appCtx.startActivity(launch)
        true
    } catch (_: Throwable) {
        false
    }

    override fun capabilities(): Set<String> = ParentOsKernelImpl.CAPABILITIES
}
