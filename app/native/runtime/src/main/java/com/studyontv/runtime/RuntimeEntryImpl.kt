package com.studyontv.runtime

import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.AccessibilityPolicy
import com.studyontv.host.GatePolicy
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeModule

/**
 * 热更内核入口：同时打进主包 APK 作为离线兜底，以及独立热更包 `com.studyontv.runtime`。
 */
class RuntimeEntryImpl : RuntimeModule {
    override val runtimeVersion: String = BuildConfig.RUNTIME_VERSION
    override val runtimeCode: Int = BuildConfig.RUNTIME_CODE
    override fun hostApiVersion(): Int = BuildConfig.HOST_API_VERSION

    @Volatile private var bridge: HostBridge? = null

    override val accessControl: AccessControlPolicy = RuntimeAccessControlPolicy()
    override val accessibility: AccessibilityPolicy = RuntimeAccessibilityPolicy(accessControl)
    override val gate: GatePolicy = RuntimeGatePolicy()

    override fun onStart(bridge: HostBridge) {
        this.bridge = bridge
        bridge.log("info", "Runtime", "runtime policy started: ${describe(bridge.env)}")
    }

    override fun onStop() {
        bridge = null
    }

    override fun describe(env: HostEnv): String =
        "runtime=$runtimeVersion($runtimeCode) host=${env.flavor}/${env.versionName}(${env.versionCode}) api=${hostApiVersion()}"
}
