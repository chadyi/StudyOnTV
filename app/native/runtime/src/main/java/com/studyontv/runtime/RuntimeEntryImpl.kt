package com.studyontv.runtime

import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeModule

/**
 * 热更内核入口：同时打进主包 APK 作为离线兜底，以及独立热更包 `com.studyontv.runtime`。
 */
class RuntimeEntryImpl : RuntimeModule {
    override val runtimeVersion: String = BuildConfig.RUNTIME_VERSION
    override val runtimeCode: Int = BuildConfig.RUNTIME_CODE
    override fun hostApiVersion(): Int = BuildConfig.HOST_API_VERSION

    override fun describe(env: HostEnv): String =
        "runtime=$runtimeVersion($runtimeCode) host=${env.flavor}/${env.versionName}(${env.versionCode}) api=${hostApiVersion()}"
}
