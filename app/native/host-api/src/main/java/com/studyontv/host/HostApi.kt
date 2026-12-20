package com.studyontv.host

/**
 * 宿主底座与热更内核之间的稳定契约。
 *
 * `:app` 只负责 Android 权限、Manifest 组件壳子、SQLite 持久化与安全鉴权红线，通过 [HostBridge] 暴露原子能力；
 * 上层策略（无障碍、锁屏、访问控制、出题判分、外部服务协议及扩展路由）全部在 `:runtime` 实现并支持原地热切换。
 */
object HostContract {
    const val HOST_API_VERSION = 4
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

/** 宿主代热更内核建立的受控 WebSocket 句柄（统一经 LocalOnlyGuard 守卫）。 */
interface HostWebSocket {
    fun sendText(text: String): Boolean
    fun sendBinary(data: ByteArray): Boolean
    fun close(code: Int = 1000, reason: String = "")
}

interface HostWebSocketListener {
    fun onOpen() {}
    fun onText(text: String) {}
    fun onBinary(data: ByteArray) {}
    fun onClosed(code: Int, reason: String) {}
    fun onFailure(message: String) {}
}

/**
 * 宿主暴露给热更内核的通用底层能力桥接接口（hostApi = 4）。
 * 所有联网原语统一经过宿主 LocalOnlyGuard 守卫，所有 KV 写入限定在 rt_ 命名空间内。
 */
interface HostBridge {
    val env: HostEnv
    fun log(level: String, tag: String, message: String)
    fun configJson(): String
    fun isTv(): Boolean
    fun showGate(reason: String): Boolean
    fun hideGates()
    fun refreshGateNow()

    // 1. 存储与通用文档原语
    fun kvGet(key: String, childScoped: Boolean = false): String = ""
    fun kvSet(key: String, value: String, childScoped: Boolean = false): Boolean = false
    fun kvRemove(key: String, childScoped: Boolean = false): Boolean = false
    fun docPut(ns: String, id: String, dataJson: String, tag: String = "", sortKey: Long = 0L, childScoped: Boolean = true): Boolean = false
    fun docGet(ns: String, id: String, childScoped: Boolean = true): String? = null
    fun docQuery(ns: String, tag: String = "", limit: Int = 50, offset: Int = 0, descending: Boolean = true, childScoped: Boolean = true): String = "[]"
    fun docDelete(ns: String, id: String, childScoped: Boolean = true): Boolean = false
    fun saveMedia(dataUrlOrBase64: String, mime: String = "image/jpeg"): String = ""
    fun readMediaDataUrl(ref: String): String = ""

    // 2. 题库通用 JSON 查询与统计原语
    fun queryQuestionsJson(filterJson: String): String = "[]"
    fun questionStatsJson(filterJson: String): String = "{}"

    // 3. 受控联网与长连接原语（严格受 LocalOnlyGuard 拦截）
    fun httpRequest(reqJson: String): String = """{"ok":false,"status":0,"error":"unsupported"}"""
    fun openWebSocket(url: String, headersJson: String = "{}", listener: HostWebSocketListener): HostWebSocket? = null

    // 4. 进程内回环调用本机 LanServer（供外网远程控制复用全部现有 API）
    fun localApi(method: String, path: String, bodyJson: String = "", asParent: Boolean = true): String =
        """{"status":501,"body":"{}"}"""

    // 5. 设备观察、播报提醒与安全受控动作
    fun deviceSnapshotJson(): String = "{}"
    fun installedAppsJson(): String = "[]"
    fun performControlAction(action: String, payloadJson: String = "{}"): String = """{"ok":false}"""
    fun speak(text: String, language: String = "") {}
    fun showReminder(text: String) {}
    fun notifyDevice(title: String, body: String) {}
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
    fun handleBridge(action: String, payloadJson: String): String? = null
    fun extraStateJson(): String? = null
    fun onEvent(type: String, payloadJson: String) {}

    fun onStart(bridge: HostBridge) {}
    fun onStop() {}
}
