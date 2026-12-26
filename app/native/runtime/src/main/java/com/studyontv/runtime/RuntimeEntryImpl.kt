package com.studyontv.runtime

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.AccessibilityPolicy
import com.studyontv.host.GatePolicy
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.LanServerPolicy
import com.studyontv.host.LearningPolicy
import com.studyontv.host.OsActivityDelegate
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import com.studyontv.host.RuntimeModule
import com.studyontv.host.ServiceProtocolPolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * 热更内核入口：同时打进主包 APK 作为离线兜底，以及独立热更包 `com.studyontv.runtime`。
 */
class RuntimeEntryImpl : RuntimeModule {
    override val runtimeVersion: String = BuildConfig.RUNTIME_VERSION
    override val runtimeCode: Int = BuildConfig.RUNTIME_CODE
    // 返回兼容下界 MIN_HOST_API，使 hostApi=5 旧底座的精确校验与 hostApi=6 新底座的范围校验同时通过
    override fun hostApiVersion(): Int = BuildConfig.MIN_HOST_API

    @Volatile private var bridge: HostBridge? = null
    @Volatile private var kernelAttached: Boolean = false

    private val accessControlPolicy = RuntimeAccessControlPolicy { bridge }
    private val accessibilityPolicy = RuntimeAccessibilityPolicy(
        accessControl = accessControlPolicy,
        bridgeProvider = { bridge },
        overlayEventVerifier = { pkg, cls ->
            if (kernelAttached) RuntimeOsController.isNonApplicationOverlayEvent(pkg, cls, accessControlPolicy) else false
        }
    )
    private val gatePolicy = RuntimeGatePolicy(
        bridgeProvider = { bridge },
        stickyWhitelistPausedProvider = { accessControlPolicy.isStickyWhitelistPausedConfirmed() },
        staleWhitelistVerifier = { pkg, isTv, whitelist ->
            if (kernelAttached) RuntimeOsController.verifyWhitelistedForeground(pkg, isTv, whitelist, accessControlPolicy)
            else RuntimeWhitelistVerifier.StaleReason.NONE
        }
    )
    override val accessControl: AccessControlPolicy = accessControlPolicy
    override val accessibility: AccessibilityPolicy = accessibilityPolicy
    override val gate: GatePolicy = gatePolicy
    override val learning: LearningPolicy = RuntimeLearningPolicy()
    override val protocols: ServiceProtocolPolicy = RuntimeServiceProtocolPolicy()
    override val lan: LanServerPolicy = RuntimeLanPolicy({ bridge }, accessControlPolicy)

    override fun onKernelAttach(kernel: OsKernel) {
        kernelAttached = true
        RuntimeOsController.attach(kernel)
    }

    override fun onKernelDetach() {
        if (!kernelAttached) return
        kernelAttached = false
        RuntimeOsController.detach()
    }

    override fun createActivityDelegate(slot: String, activity: Activity): OsActivityDelegate? =
        if (kernelAttached) RuntimeOsController.createActivityDelegate(slot, activity) else null

    override fun onBroadcast(context: Context, slot: String, intent: Intent?): Boolean =
        if (kernelAttached) RuntimeOsController.onBroadcast(context, slot, intent) else false

    override fun onStart(bridge: HostBridge) {
        this.bridge = bridge
        gatePolicy.resetState()
        accessControlPolicy.resetStickyState()
        accessibilityPolicy.resetState()
        if (kernelAttached) RuntimeOsController.resetWhitelistProbe()
        RuntimeRecentApps.resetInMemoryState()
        RuntimeAppDailyLimits.resetInMemoryState()
        RuntimeRemoteRelay.start(bridge)
        RuntimeDictation.startRuntime(bridge)
        bridge.log("info", "Runtime", "runtime policy started: ${describe(bridge.env)}")
    }

    override fun onStop() {
        gatePolicy.resetState()
        accessControlPolicy.resetStickyState()
        accessibilityPolicy.resetState()
        if (kernelAttached) RuntimeOsController.resetWhitelistProbe()
        RuntimeRecentApps.resetInMemoryState()
        RuntimeAppDailyLimits.resetInMemoryState()
        RuntimeDictation.stopRuntime()
        RuntimeRemoteRelay.stop()
        bridge = null
    }

    override fun onEvent(type: String, payloadJson: String) {
        when (type) {
            "screen_changed" -> {
                val awake = try { JSONObject(payloadJson).optBoolean("awake", true) } catch (_: Exception) { true }
                RuntimeAppDailyLimits.onScreenChanged(awake)
            }
            "day_changed" -> {
                val dayStart = try { JSONObject(payloadJson).optLong("dayStart", 0L) } catch (_: Exception) { 0L }
                RuntimeAppDailyLimits.onDayChanged(bridge, dayStart)
            }
        }
    }

    override fun handleApi(request: RuntimeApiRequest): RuntimeApiResponse? {
        if (kernelAttached) RuntimeOsController.handleApi(request)?.let { return it }
        RuntimeRemoteRelay.handleApi(request, bridge)?.let { return it }
        RuntimeDictation.handleApi(request, bridge)?.let { return it }
        if (request.method == "GET" && (
                request.path == "/api/runtime-ext/info" ||
                    request.path == "/api/runtime-ext/device/info" ||
                    request.path == "/api/runtime-ext/parent/info"
                )
        ) {
            val payload = JSONObject()
                .put("runtimeVersion", runtimeVersion)
                .put("runtimeCode", runtimeCode)
                .put("hostApi", hostApiVersion())
                .put(
                    "capabilities",
                    JSONArray(
                        listOf(
                            "accessibility", "gate", "gateTick", "accessControl", "learning",
                            "aiProtocol", "edgeTts", "dailyReport", "apiHook",
                            "storage", "net", "websocket", "localApi", "control",
                            "bridge", "events", "typeMix", "weekendQuota",
                            "lanAuth", "lanRouteIntercept", "remoteRelay", "dictation", "appDailyLimits",
                            "osKernel", "componentDelegates", "proxyActivity", "bootloaderControl"
                        )
                    )
                )
            return RuntimeApiResponse(200, payload.toString())
        }
        return null
    }

    override fun handleBridge(action: String, payloadJson: String): String? {
        if (action == "ping") {
            return JSONObject()
                .put("ok", true)
                .put("runtimeVersion", runtimeVersion)
                .put("runtimeCode", runtimeCode)
                .put("hostApi", hostApiVersion())
                .toString()
        }
        return null
    }

    override fun describe(env: HostEnv): String =
        "runtime=$runtimeVersion($runtimeCode) host=${env.flavor}/${env.versionName}(${env.versionCode}) api=${hostApiVersion()}"
}
