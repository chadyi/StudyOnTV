package com.studyontv.tv

import android.content.Context
import android.os.Build
import com.studyontv.host.AccessControlPolicy
import com.studyontv.host.AccessibilityPolicy
import com.studyontv.host.GatePolicy
import com.studyontv.host.HostContract
import com.studyontv.host.RuntimeModule
import com.studyontv.runtime.RuntimeEntryImpl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 热更内核生命周期管理：负责启动防崩回滚、双源检查、签名校验、只读落盘、Web 秒更与回退内置。
 */
internal object RuntimeManager {
    private const val MAX_BOOT_FAILS = 3

    private val builtinModule: RuntimeModule = RuntimeEntryImpl()
    @Volatile private var activeModule: RuntimeModule = builtinModule
    @Volatile private var activeVersionOverride: String = ""
    @Volatile private var activeCodeOverride: Int = 0
    @Volatile private var activeDexCode: Int = 0
    @Volatile private var activeSource: String = "builtin"
    @Volatile private var activeDexSha256: String = ""
    @Volatile private var activeAssetsRoot: File? = null
    @Volatile private var prevAssetsRoot: File? = null
    @Volatile private var stagedVersion: String = ""
    @Volatile private var stagedCode: Int = 0
    @Volatile private var latestRelease: RuntimeVerify.RuntimeRelease? = null
    @Volatile private var lastError: String = ""
    @Volatile private var lastSource: String = ""
    @Volatile private var lastCheckedAt: Long = 0L
    @Volatile private var lastLog: JSONArray = JSONArray()

    private val checkingFlag = AtomicBoolean(false)
    private val updatingFlag = AtomicBoolean(false)
    private val assetsGen = java.util.concurrent.atomic.AtomicLong(0L)
    private val assetsListeners = CopyOnWriteArrayList<() -> Unit>()

    fun addAssetsChangedListener(listener: () -> Unit) {
        assetsListeners.addIfAbsent(listener)
    }

    private fun notifyAssetsChanged() {
        assetsGen.incrementAndGet()
        for (l in assetsListeners) try { l() } catch (_: Throwable) { }
    }

    fun active(): RuntimeModule = activeModule
    fun accessibility(): AccessibilityPolicy = activeModule.accessibility
    fun gate(): GatePolicy = activeModule.gate
    fun accessControl(): AccessControlPolicy = activeModule.accessControl
    fun lan(): com.studyontv.host.LanServerPolicy = activeModule.lan

    /** 兜底执行热更策略：若动态模块抛异常，自动降级回主包内置实现，绝不拖垮无障碍或门卫服务。 */
    internal inline fun <T> withFallback(block: (RuntimeModule) -> T): T = try {
        block(activeModule)
    } catch (t: Throwable) {
        if (activeModule !== builtinModule) {
            Diag.error("Runtime", "hot runtime policy threw, falling back to builtin", t)
            block(builtinModule)
        } else throw t
    }

    /** 仅测试注入用：模拟热更模块在线切换。 */
    internal fun overrideForTest(module: RuntimeModule?) {
        activeModule = module ?: builtinModule
    }

    fun activeVersion(): String = activeVersionOverride.ifEmpty { activeModule.runtimeVersion }
    fun activeCode(): Int = if (activeCodeOverride > 0) activeCodeOverride else activeModule.runtimeCode
    fun activeSourceLabel(): String = activeSource
    fun activeAssetsDir(): File? = activeAssetsRoot?.takeIf { it.isDirectory }
    fun previousAssetsDir(): File? = prevAssetsRoot?.takeIf { it.isDirectory }
    fun activeVersionTag(): String = "${activeSource}-${activeCode()}-a${assetsGen.get()}"

    /** 通知当前热更内核系统关键事件（网络恢复、配置变更、答题完成等），单模块抛错不影响宿主主链路。 */
    fun notifyEvent(type: String, payloadJson: String = "{}") {
        try { activeModule.onEvent(type, payloadJson) } catch (t: Throwable) {
            Diag.warn("Runtime", "onEvent($type) failed: ${t.javaClass.simpleName}")
        }
    }

    private fun runtimeDir(ctx: Context): File = RuntimeStorage.runtimeDir(ctx)
    private fun optDir(ctx: Context): File = RuntimeStorage.optDir(ctx)
    private fun activePointer(ctx: Context): File = RuntimeStorage.activePointer(ctx)
    private fun allowedCerts(ctx: Context): Set<String> = RuntimeStorage.allowedCerts(ctx)

    private fun instantiateHotModule(appCtx: Context, apkFile: File, expectedCode: Int): RuntimeModule {
        val opt = File(optDir(appCtx), "r$expectedCode").apply { mkdirs() }
        val loader = RuntimeVerify.RuntimeClassLoader(apkFile.absolutePath, opt.absolutePath, RuntimeManager::class.java.classLoader!!)
        val clazz = loader.loadClass(HostContract.ENTRY_CLASS)
        val loaded = clazz.getDeclaredConstructor().newInstance() as RuntimeModule
        require(loaded.hostApiVersion() in 1..HostContract.HOST_API_VERSION && loaded.runtimeCode == expectedCode) {
            "runtime contract mismatch hostApi=${loaded.hostApiVersion()} code=${loaded.runtimeCode}"
        }
        return loaded
    }

    private fun activateModule(appCtx: Context, next: RuntimeModule): Boolean {
        val prev = activeModule
        if (prev !== next) {
            try { prev.onStop() } catch (_: Throwable) { }
            try { prev.onKernelDetach() } catch (_: Throwable) { }
        }
        activeModule = next
        val kernel = OsKernelImpl(appCtx)
        return try {
            next.onKernelAttach(kernel)
            next.onStart(kernel.bridge)
            true
        } catch (t: Throwable) {
            Diag.error("Runtime", "onStart failed for runtime=${next.runtimeCode}, reverting to builtin", t)
            if (next !== builtinModule) {
                try { next.onStop() } catch (_: Throwable) { }
                try { next.onKernelDetach() } catch (_: Throwable) { }
                activeModule = builtinModule
                activeSource = "builtin"
                try {
                    builtinModule.onKernelAttach(kernel)
                    builtinModule.onStart(kernel.bridge)
                } catch (_: Throwable) { }
            }
            false
        }
    }

    /** 进程启动时调用：按需加载已验签的只读热更内核，带两次快崩自动拉黑回退守卫。 */
    fun init(ctx: Context) {
        val appCtx = ctx.applicationContext ?: ctx
        activeVersionOverride = ""
        activeCodeOverride = 0
        activeDexCode = 0
        activeSource = "builtin"
        activeAssetsRoot = null
        activeDexSha256 = ""
        RuntimeBootGuard.reset()
        stagedVersion = ""
        stagedCode = 0
        activateModule(appCtx, builtinModule)
        if (LocalOnlyGuard.enabled) return

        val ptr = RuntimeStorage.readPointer(appCtx) ?: return
        val code = ptr.optInt("code", 0)
        val apkFile = File(runtimeDir(appCtx), "r$code/runtime.apk")
        val assetsDir = File(runtimeDir(appCtx), "r$code/assets")
        if (code <= BuildConfig.RUNTIME_CODE || !apkFile.isFile) {
            RuntimeStorage.clearPointerAndCleanup(appCtx, keepCode = -1)
            return
        }
        if (code in Prefs.runtimeBlacklist(appCtx)) {
            Diag.warn("Runtime", "skipping blacklisted runtime code=$code")
            RuntimeStorage.clearPointerAndCleanup(appCtx, keepCode = -1)
            return
        }
        val prevPending = Prefs.runtimeBootPendingCode(appCtx)
        val failCount = if (prevPending == code) Prefs.runtimeBootFailCount(appCtx) else 0
        if (failCount >= MAX_BOOT_FAILS) {
            Diag.error("Runtime", "runtime code=$code crashed $failCount times during boot, blacklisting and rolling back")
            Prefs.addRuntimeBlacklist(appCtx, code)
            Prefs.clearRuntimeBootGuard(appCtx)
            if (Prefs.runtimeVerifiedCode(appCtx) == code) Prefs.setRuntimeVerifiedCode(appCtx, 0)
            RuntimeStorage.clearPointerAndCleanup(appCtx, keepCode = -1)
            return
        }
        try {
            apkFile.setReadOnly()
            // 先完成纯文件验签，再对未验证的新内核挂起启动计次，避免验签 I/O 期间被系统杀进程误拉黑
            val verified = RuntimeVerify.verifySignedRuntimeApk(apkFile, allowedCerts(appCtx), HostContract.HOST_API_VERSION)
                ?: throw SecurityException("runtime signature or manifest verification failed")
            if (verified.runtimeCode != code) throw IllegalStateException("runtime code mismatch")
            val armProbation = RuntimeBootGuard.shouldArmBootProbation(code, Prefs.runtimeVerifiedCode(appCtx), failCount)
            if (armProbation) {
                Prefs.recordRuntimeBootAttempt(appCtx, code, failCount + 1)
                RuntimeBootGuard.markPending(code)
            }
            val loaded = instantiateHotModule(appCtx, apkFile, code)
            activeSource = "hot"
            activeDexCode = code
            activeDexSha256 = verified.dexSha256
            activeAssetsRoot = if (assetsDir.isDirectory) assetsDir else null
            if (!activateModule(appCtx, loaded)) {
                throw IllegalStateException("hot runtime onStart failed")
            }
            if (armProbation) markBootHealthy(appCtx)
            notifyAssetsChanged()
        } catch (t: Throwable) {
            Diag.error("Runtime", "failed to boot hot runtime code=$code, falling back to builtin", t)
            RuntimeBootGuard.reset()
            Prefs.addRuntimeBlacklist(appCtx, code)
            Prefs.clearRuntimeBootGuard(appCtx)
            if (Prefs.runtimeVerifiedCode(appCtx) == code) Prefs.setRuntimeVerifiedCode(appCtx, 0)
            activeSource = "builtin"
            activeDexCode = 0
            activeAssetsRoot = null
            activateModule(appCtx, builtinModule)
            RuntimeStorage.clearPointerAndCleanup(appCtx, keepCode = -1)
        }
    }

    fun markBootHealthy(ctx: Context) = RuntimeBootGuard.markHealthy(ctx, activeSource, activeCode())
    fun noteUncaughtCrash(ctx: Context, throwable: Throwable?) = RuntimeBootGuard.noteUncaughtCrash(ctx, activeSource, activeCode(), throwable)

    fun startCheck(ctx: Context) {
        if (LocalOnlyGuard.enabled) return
        if (!checkingFlag.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext ?: ctx
        Thread { try { checkNow(appCtx) } finally { checkingFlag.set(false) } }.apply { isDaemon = true }.start()
    }

    /** 双源检查热更内核：同时探测蒲公英与 GitHub，合并下载候选，保证国内外均可拉取。 */
    @Synchronized
    fun checkNow(ctx: Context): RuntimeVerify.RuntimeRelease? {
        if (LocalOnlyGuard.enabled) {
            lastLog = JSONArray()
            return null
        }
        val appCtx = ctx.applicationContext ?: ctx
        val currentCode = maxOf(activeCode(), stagedCode)
        val currentVer = if (stagedCode > activeCode()) stagedVersion else activeVersion()
        val (merged, log) = RuntimeUpdaterSources.checkDualSource(appCtx, currentVer, currentCode, HostContract.HOST_API_VERSION)
        latestRelease = merged
        lastCheckedAt = System.currentTimeMillis()
        lastLog = log
        autoApplyIfReady(appCtx)
        return merged
    }

    /** 查到兼容新内核且允许自动下载时，后台直接拉取并原地热切生效。 */
    fun autoApplyIfReady(ctx: Context) {
        val appCtx = ctx.applicationContext ?: ctx
        if (RuntimeVerify.shouldAutoApplyRuntime(
                localOnly = LocalOnlyGuard.enabled,
                autoDownload = Prefs.autoDownloadUpdate(appCtx),
                release = latestRelease,
                blacklist = Prefs.runtimeBlacklist(appCtx),
                skippedAutoCode = Prefs.runtimeSkippedAutoCode(appCtx),
            )
        ) {
            startUpdate(appCtx, autoTriggered = true)
        }
    }

    fun startUpdate(ctx: Context, autoTriggered: Boolean = false): Pair<Int, JSONObject> {
        if (LocalOnlyGuard.enabled) return 403 to JSONObject().put("error", "纯本地版本不支持在线热更新")
        val appCtx = ctx.applicationContext ?: ctx
        if (!autoTriggered) Prefs.setRuntimeSkippedAutoCode(appCtx, 0)
        if (!updatingFlag.compareAndSet(false, true)) return 200 to status(appCtx)
        lastError = ""
        Thread {
            try {
                val release = latestRelease ?: checkNow(appCtx)
                if (release == null || release.downloadUrls.isEmpty()) {
                    lastError = "当前已是最新内核"
                    return@Thread
                }
                if (release.code in Prefs.runtimeBlacklist(appCtx)) {
                    lastError = "该内核版本 v${release.version} 曾启动失败已自动隔离"
                    return@Thread
                }
                val tmp = File(runtimeDir(appCtx), "download-${release.code}.tmp")
                try {
                    val downloadedFrom = RuntimeUpdaterSources.downloadRuntimeApk(release, tmp) { lastError = it }
                    if (downloadedFrom == null) {
                        if (lastError.isEmpty()) lastError = "内核包下载失败，请检查网络"
                        return@Thread
                    }
                    val installed = installSignedRuntimeApk(appCtx, tmp, release.sha256, downloadedFrom, "auto")
                    if (!installed.optBoolean("ok")) {
                        lastError = installed.optString("error").ifEmpty { "内核包签名或兼容性校验未通过，已拒绝加载" }
                        return@Thread
                    }
                    latestRelease = null
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            } catch (e: Exception) {
                lastError = "内核更新失败：${e.message ?: e.javaClass.simpleName}"
                Diag.error("Runtime", "runtime update failed", e)
            } finally {
                updatingFlag.set(false)
            }
        }.apply { isDaemon = true }.start()
        return 200 to status(appCtx)
    }

    /** 引导加载器统一安装入口：校验签名、SHA-256、兼容性与黑名单，按 applyMode 执行即时热切或落盘待重启。 */
    @Synchronized
    internal fun installSignedRuntimeApk(
        ctx: Context,
        apkFile: File,
        expectedSha256: String = "",
        source: String = "runtime",
        applyMode: String = "auto"
    ): JSONObject {
        val appCtx = ctx.applicationContext ?: ctx
        if (LocalOnlyGuard.enabled) return JSONObject().put("ok", false).put("error", "纯本地版本不支持在线热更新")
        if (!apkFile.isFile || apkFile.length() <= 0L) return JSONObject().put("ok", false).put("error", "内核安装包不存在")
        val cleanSha = expectedSha256.trim().lowercase(java.util.Locale.US)
        if (cleanSha.isNotEmpty() && !RuntimeVerify.sha256File(apkFile).equals(cleanSha, ignoreCase = true)) {
            return JSONObject().put("ok", false).put("error", "内核包校验和不一致")
        }
        val verified = RuntimeVerify.verifySignedRuntimeApk(apkFile, allowedCerts(appCtx), HostContract.HOST_API_VERSION)
            ?: return JSONObject().put("ok", false).put("error", "内核包签名或兼容性校验未通过，已拒绝加载").also {
                Diag.error("Runtime", "rejected untrusted runtime apk from $source")
            }
        if (verified.runtimeCode in Prefs.runtimeBlacklist(appCtx)) {
            return JSONObject().put("ok", false).put("error", "该内核版本 v${verified.runtimeVersion} 曾启动失败已自动隔离")
        }
        val targetDir = File(runtimeDir(appCtx), "r${verified.runtimeCode}").apply { mkdirs() }
        val targetApk = File(targetDir, "runtime.apk")
        val targetAssets = File(targetDir, "assets")
        if (targetApk.exists()) { targetApk.setWritable(true); targetApk.delete() }
        if (apkFile.canonicalPath != targetApk.canonicalPath) {
            if (!apkFile.renameTo(targetApk)) apkFile.copyTo(targetApk, overwrite = true)
        }
        RuntimeVerify.unpackAssets(targetApk, targetAssets)
        targetApk.setReadOnly()
        RuntimeStorage.writePointer(appCtx, verified)
        lastSource = source
        lastError = ""
        val oldAssets = activeAssetsRoot
        val appliedLive: Boolean
        if (applyMode.equals("stage", ignoreCase = true)) {
            stagedVersion = verified.runtimeVersion
            stagedCode = verified.runtimeCode
            appliedLive = false
            Diag.info("Runtime", "staged runtime v${verified.runtimeVersion} (#${verified.runtimeCode}) from $source")
        } else if (activeDexSha256.isNotEmpty() && verified.dexSha256 == activeDexSha256) {
            if (oldAssets != null && oldAssets.absolutePath != targetAssets.absolutePath) prevAssetsRoot = oldAssets
            activeAssetsRoot = targetAssets
            activeVersionOverride = verified.runtimeVersion
            activeCodeOverride = verified.runtimeCode
            activeSource = "hot"
            stagedVersion = ""
            stagedCode = 0
            Prefs.setRuntimeVerifiedCode(appCtx, verified.runtimeCode)
            Prefs.clearRuntimeBootGuard(appCtx)
            appliedLive = true
            Diag.info("Runtime", "hot-swapped web assets immediately to v${verified.runtimeVersion} (#${verified.runtimeCode})")
        } else {
            val liveLoaded = try {
                instantiateHotModule(appCtx, targetApk, verified.runtimeCode)
            } catch (t: Throwable) {
                Diag.warn("Runtime", "live DEX swap deferred to next launch: ${t.javaClass.simpleName}")
                null
            }
            if (liveLoaded != null && activateModule(appCtx, liveLoaded)) {
                if (oldAssets != null && oldAssets.absolutePath != targetAssets.absolutePath) prevAssetsRoot = oldAssets
                activeAssetsRoot = targetAssets
                activeVersionOverride = ""
                activeCodeOverride = 0
                activeDexCode = verified.runtimeCode
                activeSource = "hot"
                activeDexSha256 = verified.dexSha256
                stagedVersion = ""
                stagedCode = 0
                Prefs.setRuntimeVerifiedCode(appCtx, verified.runtimeCode)
                Prefs.clearRuntimeBootGuard(appCtx)
                appliedLive = true
                Diag.info("Runtime", "live hot-swapped runtime v${verified.runtimeVersion} (#${verified.runtimeCode}) from $source")
            } else {
                stagedVersion = verified.runtimeVersion
                stagedCode = verified.runtimeCode
                appliedLive = false
                Diag.info("Runtime", "staged runtime v${verified.runtimeVersion} (#${verified.runtimeCode}) from $source")
            }
        }
        if (appliedLive) notifyAssetsChanged()
        // 仅换 Web 资源时不切 DEX，必须把当前仍挂载的 activeDexCode 与 stagedCode 留在保护集合里，防止 60 秒 GC 删掉在用或待启包
        val keepCodes = buildSet {
            add(activeCode())
            add(verified.runtimeCode)
            if (activeDexCode > 0) add(activeDexCode)
            if (stagedCode > 0) add(stagedCode)
        }
        Thread({
            try { Thread.sleep(60_000L) } catch (_: InterruptedException) { }
            prevAssetsRoot = null
            val currentKeep = buildSet {
                addAll(keepCodes)
                add(activeCode())
                if (activeDexCode > 0) add(activeDexCode)
                if (stagedCode > 0) add(stagedCode)
            }
            RuntimeStorage.cleanupOldDirs(appCtx, currentKeep)
        }, "sotv-rt-gc").apply { isDaemon = true }.start()
        return JSONObject()
            .put("ok", true)
            .put("appliedLive", appliedLive)
            .put("version", verified.runtimeVersion)
            .put("code", verified.runtimeCode)
    }

    @Synchronized
    fun rollbackToBuiltin(ctx: Context): JSONObject {
        val appCtx = ctx.applicationContext ?: ctx
        val prevCode = maxOf(activeCode(), stagedCode)
        if (prevCode > BuildConfig.RUNTIME_CODE) Prefs.setRuntimeSkippedAutoCode(appCtx, prevCode)
        Prefs.setRuntimeVerifiedCode(appCtx, 0)
        Prefs.clearRuntimeBootGuard(appCtx)
        RuntimeStorage.clearPointerAndCleanup(appCtx, keepCode = -1)
        activeVersionOverride = ""
        activeCodeOverride = 0
        activeDexCode = 0
        activeSource = "builtin"
        activeDexSha256 = ""
        activeAssetsRoot = null
        stagedVersion = ""
        stagedCode = 0
        lastError = ""
        activateModule(appCtx, builtinModule)
        notifyAssetsChanged()
        Diag.info("Runtime", "rolled back to builtin runtime v${BuildConfig.RUNTIME_VERSION} (#${BuildConfig.RUNTIME_CODE})")
        return status(appCtx)
    }

    fun status(ctx: Context): JSONObject {
        val rel = if (LocalOnlyGuard.enabled) null else latestRelease
        return JSONObject()
            .put("version", activeVersion())
            .put("code", activeCode())
            .put("source", activeSource)
            .put("builtinVersion", BuildConfig.RUNTIME_VERSION)
            .put("builtinCode", BuildConfig.RUNTIME_CODE)
            .put("hostApi", HostContract.HOST_API_VERSION)
            .put("hasUpdate", rel != null)
            .put("latestVersion", rel?.version.orEmpty())
            .put("latestCode", rel?.code ?: 0)
            .put("notes", rel?.notes.orEmpty())
            .put("stagedVersion", stagedVersion)
            .put("stagedCode", stagedCode)
            .put("checking", checkingFlag.get())
            .put("updating", updatingFlag.get())
            .put("checkedAt", lastCheckedAt)
            .put("lastSource", lastSource)
            .put("lastError", lastError)
            .put("canRollback", activeSource == "hot" || stagedCode > 0 || activePointer(ctx).exists())
            .put("log", lastLog)
    }
}
