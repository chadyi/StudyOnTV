package com.studyontv.host

/**
 * 宿主底座与热更内核之间的稳定契约。
 *
 * `:app` 只负责 Android 权限、Manifest 组件壳子、SQLite 持久化与安全鉴权红线，通过 [HostBridge] 暴露原子能力；
 * 上层策略（无障碍、锁屏、访问控制、出题判分、外部服务协议及扩展路由）全部在 `:runtime` 实现并支持原地热切换。
 */
object HostContract {
    const val HOST_API_VERSION = 3
    const val ENTRY_CLASS = "com.studyontv.runtime.RuntimeEntryImpl"
}

data class HostEnv(
    val flavor: String,
    val versionName: String,
    val versionCode: Int,
    val localOnly: Boolean,
    val debug: Boolean
)

/** 经宿主 LanServer.checkApiAccess() 鉴权放行后转交热更内核处理的动态 API 请求。 */
data class RuntimeApiRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val body: String,
    val isParent: Boolean,
    val isDevice: Boolean,
    val isLocal: Boolean
)

data class RuntimeApiResponse(
    val statusCode: Int,
    val jsonBody: String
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
    val learning: LearningPolicy
    val protocols: ServiceProtocolPolicy

    fun handleApi(request: RuntimeApiRequest): RuntimeApiResponse? = null

    fun onStart(bridge: HostBridge) {}
    fun onStop() {}
}
