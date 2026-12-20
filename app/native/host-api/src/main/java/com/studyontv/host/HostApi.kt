package com.studyontv.host

/**
 * 宿主底座与热更内核之间的稳定契约。
 *
 * `:app` 与 `:runtime` 均面向此接口编程；宿主通过子优先 ClassLoader 优先加载热更 APK 中的
 * [ENTRY_CLASS]，校验失败或回滚时无缝回退到主包内置实现。
 */
object HostContract {
    const val HOST_API_VERSION = 1
    const val ENTRY_CLASS = "com.studyontv.runtime.RuntimeEntryImpl"
}

data class HostEnv(
    val flavor: String,
    val versionName: String,
    val versionCode: Int,
    val localOnly: Boolean,
    val debug: Boolean
)

interface RuntimeModule {
    val runtimeVersion: String
    val runtimeCode: Int
    fun hostApiVersion(): Int
    fun describe(env: HostEnv): String
}
