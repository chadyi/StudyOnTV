package com.studyontv.parent

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.studyontv.parent.host.ParentHostContract
import com.studyontv.parent.runtime.ParentRuntimeEntryImpl
import org.json.JSONObject
import java.io.File

/**
 * 家长端 OS 底座 + 软件本体真机/模拟器仪器测试（零三方依赖）：
 * 在真实 Android ART 环境下验证 ParentOsKernel 挂载、ParentHomeDelegate、ParentConsoleDelegate、
 * ParentProxyActivity、AdbWizardActivity，以及真实签名 parent-runtime-pack APK 的 DexClassLoader 子优先热切与回滚。
 */
class ParentOsKernelInstrumentation : Instrumentation() {
    companion object {
        private const val STAGED_TEST_APK = "/data/local/tmp/test-parent-runtime-pack.apk"
    }

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val results = Bundle()
        try {
            val summary = runAll()
            results.putString("stream", summary)
            finish(Activity.RESULT_OK, results)
        } catch (t: Throwable) {
            results.putString("stream", android.util.Log.getStackTraceString(t))
            finish(Activity.RESULT_CANCELED, results)
        }
    }

    private fun runAll(): String {
        val ctx = targetContext
        ParentDiag.init(ctx)
        ParentRuntimeManager.init(ctx)

        val kernel = ParentOsKernelImpl(ctx)
        check(kernel.fileProviderAuthority() == "${ctx.packageName}.apk") {
            "authority mismatch: ${kernel.fileProviderAuthority()}"
        }
        val caps = kernel.bootloader.capabilities()
        for (req in listOf("parent_os_kernel_v1", "activity_delegate", "console_delegate", "proxy_activity", "bootloader_install", "bootloader_rollback")) {
            check(req in caps) { "missing capability: $req" }
        }

        // 1. 实测内置软件下的四大 Activity 壳：首页、局域网控制台、通用占位页、无线 ADB 向导
        launchAndVerify(ParentHomeActivity::class.java, Intent(ctx, ParentHomeActivity::class.java), stayAlive = true)
        launchAndVerify(
            DeviceConsoleActivity::class.java,
            Intent(ctx, DeviceConsoleActivity::class.java)
                .putExtra(DeviceConsoleActivity.EXTRA_DEVICE_ID, "emu-tv")
                .putExtra(DeviceConsoleActivity.EXTRA_DEVICE_NAME, "EmulatorTV")
                .putExtra(DeviceConsoleActivity.EXTRA_IP, "10.0.2.15")
                .putExtra(DeviceConsoleActivity.EXTRA_PORT, 8099)
                .putExtra(DeviceConsoleActivity.EXTRA_SCHEME, "http"),
            stayAlive = true
        )
        launchAndVerify(
            ParentProxyActivity::class.java,
            Intent(ctx, ParentProxyActivity::class.java).putExtra(ParentProxyActivity.EXTRA_SLOT, "proxy:runtime_info"),
            stayAlive = true
        )
        launchAndVerify(
            ParentProxyActivity::class.java,
            Intent(ctx, ParentProxyActivity::class.java).putExtra(ParentProxyActivity.EXTRA_SLOT, "proxy:nonexistent"),
            stayAlive = false
        )
        launchAndVerify(
            AdbWizardActivity::class.java,
            Intent(ctx, AdbWizardActivity::class.java).putExtra(AdbWizardActivity.EXTRA_PREFILL_IP, "10.0.2.15"),
            stayAlive = true
        )

        // 2. 实测真实编译签名的 parent-runtime-pack-debug.apk 经 DexClassLoader 子优先热切 + 热切后打开控制台与占位页 + 回滚
        val pushed = File(STAGED_TEST_APK)
        var hotSummary = "skipped-no-apk"
        if (pushed.isFile && pushed.length() > 0L) {
            val localCopy = File(ctx.cacheDir, "parent-os-test-runtime.apk")
            pushed.copyTo(localCopy, overwrite = true)
            try {
                val res = JSONObject(
                    kernel.bootloader.installPackage(
                        apkFile = localCopy,
                        expectedSha256 = "",
                        source = "emulator-test",
                        applyMode = "live"
                    )
                )
                check(res.optBoolean("ok")) { "parent installPackage failed: $res" }
                check(res.optBoolean("appliedLive")) { "expected appliedLive=true: $res" }
                check(ParentRuntimeManager.activeSourceLabel() == "hot") {
                    "source=${ParentRuntimeManager.activeSourceLabel()}"
                }
                val hotMod = ParentRuntimeManager.active()
                check(hotMod::class.java.classLoader !== ParentRuntimeEntryImpl::class.java.classLoader) {
                    "parent hot module was NOT loaded by child-first DexClassLoader"
                }

                // 在热切后的 DexClassLoader 上再次实测局域网控制台与通用占位页
                launchAndVerify(
                    DeviceConsoleActivity::class.java,
                    Intent(ctx, DeviceConsoleActivity::class.java)
                        .putExtra(DeviceConsoleActivity.EXTRA_DEVICE_ID, "emu-tv-hot")
                        .putExtra(DeviceConsoleActivity.EXTRA_DEVICE_NAME, "EmulatorTVHot")
                        .putExtra(DeviceConsoleActivity.EXTRA_IP, "10.0.2.15")
                        .putExtra(DeviceConsoleActivity.EXTRA_PORT, 8099)
                        .putExtra(DeviceConsoleActivity.EXTRA_SCHEME, "http"),
                    stayAlive = true
                )
                launchAndVerify(
                    ParentProxyActivity::class.java,
                    Intent(ctx, ParentProxyActivity::class.java).putExtra(ParentProxyActivity.EXTRA_SLOT, "proxy:runtime_info"),
                    stayAlive = true
                )

                val rb = JSONObject(kernel.bootloader.rollbackToBuiltin())
                check(rb.optString("source") == "builtin") { "rollback failed: $rb" }
                check(ParentRuntimeManager.activeSourceLabel() == "builtin") { "still hot after rollback" }
                check(ParentRuntimeManager.active()::class.java.classLoader === ParentRuntimeEntryImpl::class.java.classLoader) {
                    "builtin classLoader not restored"
                }
                hotSummary = "live-dex-hotswap+console+proxy+rollback-OK(code=${res.optInt("code")})"
            } finally {
                localCopy.delete()
                if (ParentRuntimeManager.activeSourceLabel() == "hot") {
                    ParentRuntimeManager.rollbackToBuiltin(ctx)
                }
            }
        }
        return "PASS: ParentOsKernel(hostApi=${ParentHostContract.HOST_API_VERSION}) 首页/控制台/占位页/ADB向导全壳实测与真实 DexClassLoader 热切回滚 ($hotSummary)\n"
    }

    private fun <T : Activity> launchAndVerify(clazz: Class<T>, intent: Intent, stayAlive: Boolean) {
        val monitor = addMonitor(clazz.name, null, false)
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            targetContext.startActivity(intent)
            val act = waitForMonitorWithTimeout(monitor, 10_000L)
                ?: error("${clazz.simpleName} did not launch within timeout")
            waitForIdleSync()
            if (stayAlive) {
                check(!act.isFinishing && !act.isDestroyed) { "${clazz.simpleName} finished unexpectedly" }
                act.runOnUiThread { act.finish() }
                waitForIdleSync()
            } else {
                val deadline = SystemClock.elapsedRealtime() + 3_000L
                while (!act.isFinishing && !act.isDestroyed && SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(50)
                }
                check(act.isFinishing || act.isDestroyed) { "${clazz.simpleName} did not auto-finish for unknown slot" }
            }
        } finally {
            removeMonitor(monitor)
        }
    }
}
