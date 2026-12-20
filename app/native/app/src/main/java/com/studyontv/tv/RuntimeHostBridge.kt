package com.studyontv.tv

import android.content.Context
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv

/** 宿主向热更内核暴露的薄能力桥接实现：仅转发安全原子动作，不含业务策略。 */
internal class RuntimeHostBridge(private val appCtx: Context) : HostBridge {
    override val env: HostEnv = HostEnv(
        flavor = BuildConfig.FLAVOR,
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        localOnly = LocalOnlyGuard.enabled,
        debug = BuildConfig.DEBUG
    )

    override fun log(level: String, tag: String, message: String) {
        when (level.lowercase(java.util.Locale.US)) {
            "error" -> Diag.error(tag, message)
            "warn" -> Diag.warn(tag, message)
            else -> Diag.info(tag, message)
        }
    }

    override fun configJson(): String = try {
        DeviceRuntime.store.config().toString()
    } catch (_: Throwable) {
        "{}"
    }

    override fun isTv(): Boolean = try {
        DeviceBridge.isTv(appCtx)
    } catch (_: Throwable) {
        BuildConfig.FLAVOR == "tv"
    }

    override fun showGate(reason: String): Boolean = WatchAccessibilityService.showGate(reason)

    override fun hideGates() = GateService.hideGates()

    override fun refreshGateNow() = GateService.refreshNow()
}

/** 热更内核本地目录、签名白名单与指针落盘读写，供 RuntimeManager 复用。 */
internal object RuntimeStorage {
    fun runtimeDir(ctx: Context): java.io.File = java.io.File(ctx.filesDir, "runtime").apply { mkdirs() }
    fun optDir(ctx: Context): java.io.File = java.io.File(ctx.codeCacheDir, "runtime-opt").apply { mkdirs() }
    fun activePointer(ctx: Context): java.io.File = java.io.File(runtimeDir(ctx), "active.json")

    fun allowedCerts(ctx: Context): Set<String> {
        val set = LinkedHashSet<String>()
        set.add(RuntimeVerify.RELEASE_CERT_SHA256)
        if (BuildConfig.DEBUG) set.addAll(installedCertSha256s(ctx))
        return set
    }

    @Suppress("DEPRECATION")
    private fun installedCertSha256s(ctx: Context): Set<String> = try {
        val flags = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES or android.content.pm.PackageManager.GET_SIGNATURES
        } else {
            android.content.pm.PackageManager.GET_SIGNATURES
        }
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, flags)
        val out = LinkedHashSet<String>()
        info.signatures?.forEach { out.add(RuntimeVerify.sha256Hex(it.toByteArray())) }
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.forEach { out.add(RuntimeVerify.sha256Hex(it.toByteArray())) }
        }
        out
    } catch (_: Exception) {
        emptySet()
    }

    fun readPointer(ctx: Context): org.json.JSONObject? {
        val f = activePointer(ctx)
        if (!f.isFile) return null
        return try { org.json.JSONObject(f.readText(Charsets.UTF_8)) } catch (_: Exception) { null }
    }

    fun writePointer(ctx: Context, verified: RuntimeVerify.VerifiedRuntime) {
        val tmp = java.io.File(runtimeDir(ctx), "active.json.tmp")
        val target = activePointer(ctx)
        val json = org.json.JSONObject()
            .put("version", verified.runtimeVersion)
            .put("code", verified.runtimeCode)
            .put("dexSha256", verified.dexSha256)
            .put("assetsSha256", verified.assetsSha256)
            .toString()
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun clearPointerAndCleanup(ctx: Context, keepCode: Int) {
        activePointer(ctx).delete()
        cleanupOldDirs(ctx, if (keepCode > 0) setOf(keepCode) else emptySet())
    }

    fun cleanupOldDirs(ctx: Context, keepCodes: Set<Int>) {
        val keepNames = keepCodes.map { "r$it" }.toSet()
        for (parent in listOf(runtimeDir(ctx), optDir(ctx))) {
            parent.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith("r") && child.name !in keepNames) {
                    child.walkBottomUp().forEach { it.setWritable(true); it.delete() }
                }
            }
        }
    }
}
