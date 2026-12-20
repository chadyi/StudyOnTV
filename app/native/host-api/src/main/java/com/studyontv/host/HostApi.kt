package com.studyontv.host

/**
 * 宿主底座与热更内核之间的稳定契约。
 *
 * `:app` 只负责 Android 权限、Manifest 组件壳子与系统原子能力，通过 [HostBridge] 暴露给内核；
 * 业务判定与策略实现在 `:runtime`，由子优先 ClassLoader 动态热切换并在异常时回退主包内置版本。
 */
object HostContract {
    const val HOST_API_VERSION = 2
    const val ENTRY_CLASS = "com.studyontv.runtime.RuntimeEntryImpl"
}

data class HostEnv(
    val flavor: String,
    val versionName: String,
    val versionCode: Int,
    val localOnly: Boolean,
    val debug: Boolean
)

/** 宿主暴露给热更内核的薄能力桥接接口。 */
interface HostBridge {
    val env: HostEnv
    fun log(level: String, tag: String, message: String)
    fun configJson(): String
    fun isTv(): Boolean
    fun showGate(reason: String): Boolean
    fun hideGates()
    fun refreshGateNow()
}

interface RuntimeModule {
    val runtimeVersion: String
    val runtimeCode: Int
    fun hostApiVersion(): Int
    fun describe(env: HostEnv): String

    val accessibility: AccessibilityPolicy
    val gate: GatePolicy
    val accessControl: AccessControlPolicy

    fun onStart(bridge: HostBridge) {}
    fun onStop() {}
}
