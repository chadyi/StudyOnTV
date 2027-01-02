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
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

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
    // 区分同进程内键盘/切窗重建与关机重启、STR 息屏唤醒，防止多孩家庭重启后继续卡在上一个孩子未答完的题里
    private val sessionBootId: String = UUID.randomUUID().toString().replace("-", "").take(12)
    private val sleepEpoch = AtomicInteger(0)

    private val accessControlPolicy = RuntimeAccessControlPolicy { bridge }
    private val lanPolicy = RuntimeLanPolicy({ bridge }, accessControlPolicy)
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
        },
        standbyVerifier = { pkg, isTv ->
            val cls = accessibilityPolicy.observedClassFor(pkg)
            if (kernelAttached) RuntimeOsController.isStandbyForeground(pkg, isTv, cls)
            else RuntimeStandbyGuard.isStandbyForeground(pkg, cls, isTv, audioActive = false)
        },
        onStandbyChanged = { enteringStandby ->
            if (enteringStandby) sleepEpoch.incrementAndGet()
            RuntimeAppDailyLimits.onScreenChanged(!enteringStandby)
            RuntimeRemoteRelay.notifyStateChanged("screen")
        },
        mediaPlaybackActiveProvider = {
            RuntimeOsController.mediaPlaybackProbeForTest?.invoke()
                ?: if (kernelAttached) RuntimeOsController.isMediaPlaybackActive() else true
        },
        onTempUnlockObserved = {
            lanPolicy.suppressRecentlyVerifiedWindow()
        },
        gateServiceProvider = {
            if (kernelAttached) RuntimeOsController.currentKernel()?.activeGateService() else null
        }
    )
    init {
        accessControlPolicy.observedClassProvider = { accessibilityPolicy.observedClassFor(it) }
    }
    override val accessControl: AccessControlPolicy = accessControlPolicy
    override val accessibility: AccessibilityPolicy = accessibilityPolicy
    override val gate: GatePolicy = gatePolicy
    override val learning: LearningPolicy = RuntimeLearningPolicy()
    override val protocols: ServiceProtocolPolicy = RuntimeServiceProtocolPolicy()
    override val lan: LanServerPolicy = lanPolicy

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
        if (kernelAttached) RuntimeOsController.createActivityDelegate(slot, activity, gatePolicy) else null

    override fun onBroadcast(context: Context, slot: String, intent: Intent?): Boolean =
        if (kernelAttached) RuntimeOsController.onBroadcast(context, slot, intent) else false

    override fun onStart(bridge: HostBridge) {
        this.bridge = bridge
        gatePolicy.resetState()
        accessControlPolicy.resetStickyState()
        lanPolicy.clearRecentlyVerifiedWindowSuppression()
        accessibilityPolicy.resetState()
        if (kernelAttached) RuntimeOsController.resetWhitelistProbe()
        RuntimeRecentApps.resetInMemoryState()
        RuntimeAppDailyLimits.resetInMemoryState()
        RuntimeExemptApps.resetInMemoryState()
        RuntimeTvTextInput.resetInMemoryState()
        RuntimePhotoInput.resetInMemoryState()
        RuntimeMediaPause.gateActiveProvider = { gatePolicy.lastTickHasGateOverlay() }
        RuntimeRemoteRelay.start(bridge)
        RuntimeDictation.startRuntime(bridge)
        RuntimeHolidaySync.start(bridge)
        bridge.log("info", "Runtime", "runtime policy started: ${describe(bridge.env)}")
    }

    override fun onStop() {
        gatePolicy.resetState()
        accessControlPolicy.resetStickyState()
        lanPolicy.clearRecentlyVerifiedWindowSuppression()
        accessibilityPolicy.resetState()
        if (kernelAttached) RuntimeOsController.resetWhitelistProbe()
        RuntimeRecentApps.resetInMemoryState()
        RuntimeAppDailyLimits.resetInMemoryState()
        RuntimeExemptApps.resetInMemoryState()
        RuntimeTvTextInput.resetInMemoryState()
        RuntimePhotoInput.resetInMemoryState()
        RuntimeHolidaySync.stop()
        RuntimeDictation.stopRuntime()
        RuntimeRemoteRelay.stop()
        RuntimeSpeechEngine.stopRuntime()
        RuntimeMediaPause.stopRuntime()
        bridge = null
    }

    override fun onEvent(type: String, payloadJson: String) {
        when (type) {
            "store_ready" -> {
                RuntimeRemoteRelay.retryLoadIfStorePending(bridge)
            }
            "screen_changed" -> {
                val awake = try { JSONObject(payloadJson).optBoolean("awake", true) } catch (_: Exception) { true }
                if (!awake) sleepEpoch.incrementAndGet()
                RuntimeAppDailyLimits.onScreenChanged(awake)
                RuntimeRemoteRelay.retryLoadIfStorePending(bridge)
                RuntimeRemoteRelay.notifyStateChanged("screen")
            }
            "day_changed" -> {
                val dayStart = try { JSONObject(payloadJson).optLong("dayStart", 0L) } catch (_: Exception) { 0L }
                RuntimeAppDailyLimits.onDayChanged(bridge, dayStart)
                RuntimeHolidaySync.onDayChanged(bridge, dayStart)
                RuntimeRemoteRelay.notifyStateChanged("day")
            }
            "config_saved" -> {
                RuntimeRemoteRelay.retryLoadIfStorePending(bridge)
                RuntimeHolidaySync.onConfigSaved(bridge, payloadJson)
            }
            "parent_verified" -> {
                lanPolicy.clearRecentlyVerifiedWindowSuppression()
                accessControlPolicy.clearRecentlyVerifiedSuppression()
            }
        }
    }

    override fun handleApi(request: RuntimeApiRequest): RuntimeApiResponse? {
        RuntimeAdbTools.handleApi(request, bridge, if (kernelAttached) RuntimeOsController.currentKernel() else null)?.let { return it }
        RuntimeDeviceBadges.handleCommunityBadgeApi(request, bridge)?.let { return it }
        if (kernelAttached) {
            RuntimeDeviceBadges.handleApi(request, RuntimeOsController.currentKernel())?.let { return it }
            RuntimeYearSummary.handleApi(request, RuntimeOsController.currentKernel())?.let { return it }
            RuntimeOsController.handleApi(request)?.let { return it }
        }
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
                            "adbTools", "osKernel", "componentDelegates", "proxyActivity", "bootloaderControl",
                            "speechEngine", "mediaPause", "remoteKeyMap", "photoInput"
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
        if (action == "openParent") {
            val kernel = if (kernelAttached) RuntimeOsController.currentKernel() else null
            val parentCls = kernel?.componentClass("parent")
                ?: return JSONObject().put("ok", false).put("handled", false).toString()
            gatePolicy.beginParentLaunchGrace(gatePolicy.nowElapsedMs(), 3_000L)
            if (shouldDelegateOpenParentToActivity(payloadJson)) {
                return JSONObject().put("ok", true).put("handled", false).toString()
            }
            return try {
                kernel.appContext.startActivity(
                    Intent(kernel.appContext, parentCls).addFlags(parentLaunchIntentFlags())
                )
                JSONObject().put("ok", true).put("handled", true).toString()
            } catch (t: Throwable) {
                kernel.log("warn", "Gate", "runtime openParent startActivity failed: ${t.javaClass.simpleName}: ${t.message ?: ""}")
                JSONObject().put("ok", false).put("handled", true).put("fallbackAdmin", true).toString()
            }
        }
        if (action == "enterOverlayAdmin") {
            gatePolicy.setOverlayAdminActive(true)
            accessControlPolicy.clearRecentlyVerifiedSuppression()
            bridge?.log("warn", "Gate", "ParentActivity blocked or delayed, falling back to in-overlay /admin/ (runtime)")
            return JSONObject().put("ok", true).toString()
        }
        if (action == "exitOverlayAdmin") {
            gatePolicy.setOverlayAdminActive(false)
            return JSONObject().put("ok", true).toString()
        }
        if (action == "openTextInput") {
            val kernel = (if (kernelAttached) RuntimeOsController.currentKernel() else null)
                ?: return JSONObject().put("ok", false).put("handled", false).toString()
            return RuntimeTvTextInput.open(kernel, gatePolicy, payloadJson)
        }
        if (action == "takeTextInputResult") {
            return RuntimeTvTextInput.takeResult(payloadJson)
        }
        if (action == "openPhotoInput") {
            val kernel = (if (kernelAttached) RuntimeOsController.currentKernel() else null)
                ?: return JSONObject().put("ok", false).put("handled", false).toString()
            return RuntimePhotoInput.open(kernel, gatePolicy, payloadJson)
        }
        if (action == "takePhotoInputResult") {
            return RuntimePhotoInput.takeResult(payloadJson)
        }
        if (action == "notifyParentUnlock") {
            lanPolicy.suppressRecentlyVerifiedWindow()
            accessControlPolicy.clearRecentlyVerifiedSuppression()
            accessControlPolicy.invalidateOverrideCache(2_500L)
            RuntimeAppDailyLimits.clearLastBlocked()
            bridge?.refreshGateNow()
            return JSONObject().put("ok", true).toString()
        }
        if (action == "launchExemptApp") {
            val kernel = if (kernelAttached) RuntimeOsController.currentKernel() else null
            return RuntimeExemptApps.launch(bridge, kernel, gatePolicy, accessControlPolicy, payloadJson)
        }
        RuntimeMediaPause.handleBridge(action, payloadJson)?.let { return it }
        RuntimeSpeechEngine.handleBridge(action, payloadJson)?.let { return it }
        return null
    }

    override fun extraStateJson(): String = JSONObject()
        .put("sessionToken", "$sessionBootId:${sleepEpoch.get()}")
        .toString()

    override fun describe(env: HostEnv): String =
        "runtime=$runtimeVersion($runtimeCode) host=${env.flavor}/${env.versionName}(${env.versionCode}) api=${hostApiVersion()}"

    companion object {
        /** 前台 Activity 已持有任务栈时交还宿主 DeviceBridge.openParent 压栈，避免 NEW_TASK 复用旧 MainActivity 任务。 */
        fun shouldDelegateOpenParentToActivity(payloadJson: String): Boolean {
            if (payloadJson.isBlank()) return false
            return try {
                val obj = JSONObject(payloadJson)
                obj.has("overlay") && !obj.optBoolean("overlay", true)
            } catch (_: Exception) {
                false
            }
        }

        /** 从悬浮窗后台拉起 ParentActivity 必须带 MULTIPLE_TASK，避免 Android 复用已存在的 MainActivity 任务栈导致闪回锁屏。 */
        fun parentLaunchIntentFlags(): Int =
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
    }
}
