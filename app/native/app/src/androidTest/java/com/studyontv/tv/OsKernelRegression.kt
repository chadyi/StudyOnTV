package com.studyontv.tv

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import com.studyontv.host.HostContract
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.runtime.RuntimeEntryImpl
import com.studyontv.runtime.RuntimeOsController
import org.json.JSONObject
import java.io.File

/**
 * OS 底座 + 软件本体真机/模拟器专项回归（-e osKernel 1）：
 * 在真实 Android ART 环境下验证 OsKernel 挂载、ProxyActivity 拉起、
 * 真实编译签名的 runtime-pack APK 经 DexClassLoader 子优先热切、热切后拉起占位页与一键回滚内置。
 */
internal object OsKernelRegression {
    private const val STAGED_TEST_APK = "/data/local/tmp/test-runtime-pack.apk"

    fun run(inst: Instrumentation): String {
        val ctx: Context = inst.targetContext
        DeviceRuntime.ensure(ctx)

        // 1. 验证内置软件已挂载 OsKernel，能直读真实 Android 系统态
        val builtinKernel = RuntimeOsController.currentKernel()
            ?: error("builtin runtime did not attach OsKernel")
        check(builtinKernel.fileProviderAuthority() == "${ctx.packageName}.apk") {
            "unexpected authority: ${builtinKernel.fileProviderAuthority()}"
        }
        check(builtinKernel.componentClass("proxy") == ProxyActivity::class.java) {
            "missing ProxyActivity componentClass"
        }
        check(builtinKernel.componentClass("translucent") == TranslucentProxyActivity::class.java) {
            "missing TranslucentProxyActivity componentClass"
        }
        val caps = builtinKernel.bootloader.capabilities()
        for (req in listOf("os_kernel_v1", "activity_delegate", "service_delegate", "proxy_activity", "bootloader_install", "bootloader_rollback")) {
            check(req in caps) { "missing capability: $req" }
        }

        val builtinInfoResp = RuntimeManager.active().handleApi(
            RuntimeApiRequest("GET", "/api/runtime-ext/os-info", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
        ) ?: error("os-info returned null")
        check(builtinInfoResp.statusCode == 200) { "os-info status=${builtinInfoResp.statusCode}" }
        val builtinInfo = JSONObject(builtinInfoResp.jsonBody)
        check(builtinInfo.optBoolean("attached")) { "os-info attached=false" }
        check(builtinInfo.optInt("hostApi") == HostContract.HOST_API_VERSION) {
            "hostApi mismatch: ${builtinInfo.optInt("hostApi")}"
        }

        // 设备令牌不得访问 os-info
        val deviceDenied = RuntimeManager.active().handleApi(
            RuntimeApiRequest("GET", "/api/runtime-ext/os-info", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
        )
        check(deviceDenied == null) { "device token must not access os-info" }

        // 2. 在真实 Android ActivityManager 中拉起 ProxyActivity("proxy:runtime_info")
        verifyProxyLaunch(inst, builtinKernel, "proxy:runtime_info", expectStayAlive = true)
        verifyProxyLaunch(inst, builtinKernel, "proxy:does_not_exist", expectStayAlive = false)

        // 3. 若测试脚本推送了真实编译签名的 runtime-pack-debug.apk，验证完整 DexClassLoader 子优先热切与回滚
        val pushed = File(STAGED_TEST_APK)
        var hotSummary = "skipped-no-apk"
        if (pushed.isFile && pushed.length() > 0L) {
            val localCopy = File(ctx.cacheDir, "os-kernel-test-runtime.apk")
            pushed.copyTo(localCopy, overwrite = true)
            try {
                val installJson = JSONObject(
                    builtinKernel.bootloader.installPackage(
                        apkFile = localCopy,
                        expectedSha256 = "",
                        source = "emulator-test",
                        applyMode = "live"
                    )
                )
                check(installJson.optBoolean("ok")) { "installPackage failed: $installJson" }
                check(installJson.optBoolean("appliedLive")) { "expected appliedLive=true: $installJson" }
                check(RuntimeManager.activeSourceLabel() == "hot") { "source=${RuntimeManager.activeSourceLabel()}" }

                val hotModule = RuntimeManager.active()
                check(hotModule::class.java.classLoader !== RuntimeEntryImpl::class.java.classLoader) {
                    "hot module was NOT loaded by child-first DexClassLoader"
                }

                val hotInfoResp = hotModule.handleApi(
                    RuntimeApiRequest("GET", "/api/runtime-ext/os-info", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
                ) ?: error("hot os-info returned null")
                check(hotInfoResp.statusCode == 200) { "hot os-info status=${hotInfoResp.statusCode}" }
                val hotInfo = JSONObject(hotInfoResp.jsonBody)
                check(hotInfo.optBoolean("attached")) { "hot os-info attached=false" }
                check(hotInfo.optJSONObject("bootloader")?.optString("source") == "hot") {
                    "hot bootloader status mismatch: $hotInfo"
                }

                // 在热切后的 DexClassLoader 上再次拉起 ProxyActivity，证明热更代码直接渲染系统页面
                verifyProxyLaunch(inst, builtinKernel, "proxy:runtime_info", expectStayAlive = true)

                // 回滚内置并校验 ClassLoader 恢复
                val rbJson = JSONObject(builtinKernel.bootloader.rollbackToBuiltin())
                check(rbJson.optString("source") == "builtin") { "rollback failed: $rbJson" }
                check(RuntimeManager.activeSourceLabel() == "builtin") { "still hot after rollback" }
                check(RuntimeManager.active()::class.java.classLoader === RuntimeEntryImpl::class.java.classLoader) {
                    "builtin classLoader not restored after rollback"
                }
                hotSummary = "live-dex-hotswap+proxy+rollback-OK(code=${installJson.optInt("code")})"
            } finally {
                localCopy.delete()
                if (RuntimeManager.activeSourceLabel() == "hot") {
                    RuntimeManager.rollbackToBuiltin(ctx)
                }
            }
        }
        return "PASS: OsKernel(hostApi=${HostContract.HOST_API_VERSION}) 挂载、鉴权隔离、ProxyActivity 实测与真实 DexClassLoader 热切回滚 ($hotSummary)\n"
    }

    private fun verifyProxyLaunch(
        inst: Instrumentation,
        kernel: com.studyontv.host.OsKernel,
        slot: String,
        expectStayAlive: Boolean
    ) {
        val monitor = inst.addMonitor(ProxyActivity::class.java.name, null, false)
        try {
            val started = kernel.openProxyActivity(slot, Bundle().apply { putString("from", "os_regression") })
            check(started) { "openProxyActivity($slot) returned false" }
            val act = inst.waitForMonitorWithTimeout(monitor, 10_000L)
                ?: error("ProxyActivity($slot) did not launch within timeout")
            inst.waitForIdleSync()
            if (expectStayAlive) {
                check(!act.isFinishing && !act.isDestroyed) { "ProxyActivity($slot) finished unexpectedly" }
                act.runOnUiThread { act.finish() }
                inst.waitForIdleSync()
            } else {
                // 未知槽位应自动安全退出不崩溃
                val deadline = android.os.SystemClock.elapsedRealtime() + 3_000L
                while (!act.isFinishing && !act.isDestroyed && android.os.SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(50)
                }
                check(act.isFinishing || act.isDestroyed) { "unknown proxy slot did not auto-finish" }
            }
        } finally {
            inst.removeMonitor(monitor)
        }
    }
}
