package com.studyontv.runtime

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import com.studyontv.host.AccessControlPolicy
import java.io.File
import java.util.Locale
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.studyontv.host.OsActivityDelegate
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONArray
import org.json.JSONObject

/**
 * 受控端软件本体 OS 级控制器：
 * 直接通过 [OsKernel] 访问真实 Android SDK 能力（AudioManager / PowerManager / KeyguardManager /
 * AccessibilityService / ProxyActivity / Bootloader），不依赖宿主写死业务字段或动作包装。
 */
object RuntimeOsController {
    @Volatile private var kernelRef: OsKernel? = null
    @Volatile var mediaPlaybackProbeForTest: (() -> Boolean)? = null
    @Volatile private var lastPendingInstallSessionId: Int = -1
    @Volatile private var lastFallbackInstallSessionId: Int = -1
    @Volatile private var lastUsageQueriedWallMs: Long = 0L
    @Volatile private var cachedLauncherPkg: String? = null
    @Volatile private var cachedLauncherAtMs: Long = 0L
    @Volatile private var cachedImePkgs: Set<String> = emptySet()
    @Volatile private var cachedImeAtMs: Long = 0L
    @Volatile private var cachedSettingsPkgs: Set<String> = emptySet()
    @Volatile private var cachedSettingsAtMs: Long = 0L
    private val usageTracker = RuntimeWhitelistVerifier.UsageEventTracker()

    fun attach(kernel: OsKernel) {
        kernelRef = kernel
        resetWhitelistProbe()
    }

    fun detach() {
        kernelRef = null
        resetWhitelistProbe()
    }

    fun resetWhitelistProbe() {
        lastUsageQueriedWallMs = 0L
        usageTracker.reset()
    }

    fun currentKernel(): OsKernel? = kernelRef

    /** 通过真实系统上下文直接采样音频、屏幕锁屏、无障碍窗口及引导器状态。 */
    fun inspectOsStateJson(): JSONObject {
        val k = kernelRef ?: return JSONObject().put("attached", false)
        val ctx = k.appContext
        val audioActive = try {
            (ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.isMusicActive == true
        } catch (_: Throwable) { false }
        val interactive = try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) pm?.isInteractive == true else true
        } catch (_: Throwable) { true }
        val keyguardLocked = try {
            (ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
        } catch (_: Throwable) { false }
        val a11yService = k.activeAccessibilityService()
        val windowCount = try {
            if (a11yService != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) a11yService.windows?.size ?: 0 else 0
        } catch (_: Throwable) { 0 }
        val bootStatus = try { JSONObject(k.bootloader.statusJson()) } catch (_: Throwable) { JSONObject() }
        return JSONObject()
            .put("attached", true)
            .put("hostApi", BuildConfig.HOST_API_VERSION)
            .put("runtimeVersion", BuildConfig.RUNTIME_VERSION)
            .put("runtimeCode", BuildConfig.RUNTIME_CODE)
            .put("flavor", k.env.flavor)
            .put("localOnly", k.env.localOnly)
            .put("fileProviderAuthority", k.fileProviderAuthority())
            .put("audioActive", audioActive)
            .put("interactive", interactive)
            .put("keyguardLocked", keyguardLocked)
            .put("gateServiceAlive", k.activeGateService() != null)
            .put("accessibilityAlive", a11yService != null)
            .put("accessibilityWindowCount", windowCount)
            .put("capabilities", JSONArray(k.bootloader.capabilities().sorted()))
            .put("bootloader", bootStatus)
    }

    fun handleApi(request: RuntimeApiRequest): RuntimeApiResponse? {
        if (!request.isParent) return null
        if (request.method == "GET" && request.path == "/api/runtime-ext/os-info") {
            return RuntimeApiResponse(200, inspectOsStateJson().toString())
        }
        if (request.method == "POST" && request.path == "/api/runtime-ext/os-rollback") {
            val k = kernelRef ?: return RuntimeApiResponse(503, """{"ok":false,"error":"kernel_not_attached"}""")
            return RuntimeApiResponse(200, k.bootloader.rollbackToBuiltin())
        }
        if (request.method == "POST" && request.path == "/api/runtime-ext/os-open-info") {
            val k = kernelRef ?: return RuntimeApiResponse(503, """{"ok":false,"error":"kernel_not_attached"}""")
            val ok = k.openProxyActivity("proxy:runtime_info")
            return RuntimeApiResponse(200, JSONObject().put("ok", ok).toString())
        }
        return null
    }

    /** 通用占位 Activity 槽位路由：未来新增任意原生页面均在此分发，无需再修改宿主 Manifest。 */
    fun createActivityDelegate(slot: String, activity: Activity): OsActivityDelegate? =
        createActivityDelegate(slot, activity, gatePolicy = null)

    internal fun createActivityDelegate(slot: String, activity: Activity, gatePolicy: RuntimeGatePolicy?): OsActivityDelegate? {
        if (slot == "proxy:runtime_info") return RuntimeInfoActivityDelegate(activity)
        if (slot == RuntimeTvTextInput.SLOT && gatePolicy != null) {
            val k = kernelRef ?: return null
            return RuntimeTvTextInput.createDelegate(activity, k, gatePolicy)
        }
        if (slot == RuntimePhotoInput.SLOT && gatePolicy != null) {
            val k = kernelRef ?: return null
            return RuntimePhotoInput.createDelegate(activity, k, gatePolicy)
        }
        return null
    }

    /**
     * 通过 OsKernel 读取实时无障碍窗口与独立 UsageEvents 状态机，核验宿主上报的白名单前台是否已退后台或被覆盖。
     * 返回非 NONE 时，RuntimeGatePolicy 会立即恢复计时、角标与锁屏拦截。
     */
    fun verifyWhitelistedForeground(
        whitelistedPkg: String,
        isTv: Boolean,
        whitelist: Set<String>,
        accessControl: AccessControlPolicy
    ): RuntimeWhitelistVerifier.StaleReason {
        val k = kernelRef ?: return RuntimeWhitelistVerifier.StaleReason.NONE
        val ctx = k.appContext
        val selfPkg = ctx.packageName
        val launcher = resolveLauncherPackage(ctx)
        val audioPlaying = isAudioActive(ctx)
        val isExcluded: (String) -> Boolean = { pkg ->
            isExcludedPackage(ctx, pkg, selfPkg, accessControl)
        }
        val isLauncher: (String) -> Boolean = { pkg ->
            RuntimeWhitelistVerifier.isKnownLauncher(pkg, launcher)
        }

        val a11y = k.activeAccessibilityService()
        if (a11y != null) {
            val active = readActiveWindow(a11y)
            val windows = collectVisibleWindows(a11y)
            val windowReason = RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = whitelistedPkg,
                isTv = isTv,
                whitelist = whitelist,
                activeWindowPkg = active?.first,
                activeWindowType = active?.second,
                windows = windows,
                isExcluded = isExcluded,
                isLauncher = isLauncher,
                audioPlaying = audioPlaying
            )
            if (windowReason != RuntimeWhitelistVerifier.StaleReason.NONE) return windowReason
        }

        if (hasUsageAccess(ctx)) {
            syncUsageEvents(ctx, selfPkg, accessControl)
            val usageReason = usageTracker.evaluate(
                whitelistedPkg = whitelistedPkg,
                isTv = isTv,
                whitelist = whitelist,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                isExcluded = isExcluded,
                isLauncher = isLauncher,
                audioPlaying = audioPlaying
            )
            if (usageReason != RuntimeWhitelistVerifier.StaleReason.NONE) return usageReason
        }

        return RuntimeWhitelistVerifier.StaleReason.NONE
    }

    /** 识别电视假待机黑屏与息屏时钟（#255），仅在必要时才查询 AudioManager。 */
    fun isStandbyForeground(pkg: String?, isTv: Boolean, observedClass: String?): Boolean {
        if (!RuntimeStandbyGuard.needsAudioCheck(pkg, observedClass, isTv)) {
            return RuntimeStandbyGuard.isStandbyForeground(pkg, observedClass, isTv, audioActive = false)
        }
        val audioActive = kernelRef?.let { isAudioActive(it.appContext) } ?: false
        return RuntimeStandbyGuard.isStandbyForeground(pkg, observedClass, isTv, audioActive)
    }

    /** 校验一条无障碍窗口事件是否属于后台应用的非应用级悬浮窗，防止其覆写宿主 lastPackage。 */
    fun isNonApplicationOverlayEvent(
        pkg: String,
        className: String?,
        accessControl: AccessControlPolicy
    ): Boolean {
        val k = kernelRef ?: return false
        val a11y = k.activeAccessibilityService() ?: return false
        val ctx = k.appContext
        val selfPkg = ctx.packageName
        val active = readActiveWindow(a11y)
        val windows = collectVisibleWindows(a11y)
        return RuntimeWhitelistVerifier.isNonApplicationOverlayEvent(
            pkg = pkg,
            className = className,
            activeWindowPkg = active?.first,
            activeWindowType = active?.second,
            windows = windows,
            isExcluded = { p -> isExcludedPackage(ctx, p, selfPkg, accessControl) }
        )
    }

    private fun isExcludedPackage(
        ctx: Context,
        pkg: String,
        selfPkg: String,
        accessControl: AccessControlPolicy
    ): Boolean {
        if (pkg == selfPkg) return true
        if (accessControl.isTransientPackage(pkg)) return true
        if (accessControl.isKnownSettingsPackage(pkg)) return true
        if (RuntimeWhitelistVerifier.isDialerPackage(pkg)) return true
        if (isInputMethod(ctx, pkg)) return true
        return pkg in resolveSettingsPackages(ctx, selfPkg)
    }

    private fun isAudioActive(ctx: Context): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val music = am?.isMusicActive == true
        val players = if (am != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { am.activePlaybackConfigurations.isNotEmpty() } catch (_: Throwable) { false }
        } else false
        music || players
    } catch (_: Throwable) {
        false
    }

    /**
     * 判断当前是否有真实影音媒体在播放（供「未播放视频时暂停计时」使用）：
     * API 26+ 仅认 MEDIA / GAME / UNKNOWN 音频用途，避免遥控器按键提示音误重置暂停状态；
     * 无法访问系统服务时保守返回 true，不误停正常计时。
     */
    fun isMediaPlaybackActive(): Boolean {
        mediaPlaybackProbeForTest?.let { return it() }
        val ctx = kernelRef?.appContext ?: return true
        return try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
            @Suppress("DEPRECATION")
            val music = try { am.isMusicActive } catch (_: Throwable) { false }
            val mediaPlayer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    am.activePlaybackConfigurations.any { cfg ->
                        val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_MEDIA
                        usage == AudioAttributes.USAGE_MEDIA ||
                            usage == AudioAttributes.USAGE_GAME ||
                            usage == AudioAttributes.USAGE_UNKNOWN
                    }
                } catch (_: Throwable) {
                    false
                }
            } else {
                false
            }
            music || mediaPlayer
        } catch (_: Throwable) {
            true
        }
    }

    private fun resolveLauncherPackage(ctx: Context): String? {
        val now = SystemClock.elapsedRealtime()
        if (cachedLauncherAtMs > 0L && now - cachedLauncherAtMs < 15_000L) return cachedLauncherPkg
        val resolved = try {
            ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                ?.activityInfo?.packageName
        } catch (_: Throwable) {
            null
        }
        cachedLauncherPkg = resolved
        cachedLauncherAtMs = now
        return resolved
    }

    private fun isInputMethod(ctx: Context, pkg: String): Boolean {
        if (RuntimeWhitelistVerifier.isInputMethodName(pkg)) return true
        val now = SystemClock.elapsedRealtime()
        if (cachedImeAtMs == 0L || now - cachedImeAtMs > 60_000L) {
            cachedImePkgs = try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.enabledInputMethodList?.mapNotNull { it.packageName }?.toSet() ?: emptySet()
            } catch (_: Throwable) {
                emptySet()
            }
            cachedImeAtMs = now
        }
        return pkg in cachedImePkgs
    }

    private fun resolveSettingsPackages(ctx: Context, selfPkg: String): Set<String> {
        val now = SystemClock.elapsedRealtime()
        if (cachedSettingsAtMs > 0L && now - cachedSettingsAtMs < 300_000L) return cachedSettingsPkgs
        val out = HashSet<String>(4)
        try {
            val pm = ctx.packageManager
            val pkg = pm.resolveActivity(Intent(android.provider.Settings.ACTION_SETTINGS), 0)?.activityInfo?.packageName
            if (!pkg.isNullOrEmpty() && pkg != "android" && pkg != selfPkg) out.add(pkg)
        } catch (_: Throwable) { }
        cachedSettingsPkgs = out
        cachedSettingsAtMs = now
        return out
    }

    @Suppress("DEPRECATION")
    private fun readActiveWindow(svc: AccessibilityService): Pair<String?, Int?>? {
        val root = try { svc.rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        var pkg: String? = null
        var type: Int? = null
        try {
            pkg = root.packageName?.toString()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val win = try { root.window } catch (_: Throwable) { null }
                if (win != null) {
                    try {
                        type = win.type
                    } finally {
                        if (Build.VERSION.SDK_INT < 34) {
                            try { win.recycle() } catch (_: Throwable) { }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (Build.VERSION.SDK_INT < 34) {
                try { root.recycle() } catch (_: Throwable) { }
            }
        }
        return pkg to type
    }

    @Suppress("DEPRECATION")
    private fun collectVisibleWindows(svc: AccessibilityService): List<RuntimeWhitelistVerifier.VisibleWindow> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return emptyList()
        val raw = try { svc.windows } catch (_: Throwable) { null } ?: return emptyList()
        val out = ArrayList<RuntimeWhitelistVerifier.VisibleWindow>(raw.size)
        val rect = Rect()
        for (win in raw) {
            try {
                val type = win.type
                win.getBoundsInScreen(rect)
                if (type != RuntimeWhitelistVerifier.WINDOW_TYPE_APPLICATION || rect.width() <= 0 || rect.height() <= 0) {
                    continue
                }
                val root = try { win.root } catch (_: Throwable) { null }
                val pkg = try {
                    root?.packageName?.toString()
                } finally {
                    if (root != null && Build.VERSION.SDK_INT < 34) {
                        try { root.recycle() } catch (_: Throwable) { }
                    }
                }
                val inPip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try { win.isInPictureInPictureMode } catch (_: Throwable) { false }
                } else false
                out.add(
                    RuntimeWhitelistVerifier.VisibleWindow(
                        pkg = pkg,
                        windowType = type,
                        layer = win.layer,
                        inPictureInPicture = inPip,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom
                    )
                )
            } catch (_: Throwable) {
            } finally {
                if (Build.VERSION.SDK_INT < 34) {
                    try { win.recycle() } catch (_: Throwable) { }
                }
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun hasUsageAccess(ctx: Context): Boolean = try {
        val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Throwable) {
        false
    }

    @Suppress("DEPRECATION")
    private fun syncUsageEvents(ctx: Context, selfPkg: String, accessControl: AccessControlPolicy) {
        try {
            val manager = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return
            val nowWall = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val prev = lastUsageQueriedWallMs
            if (prev > 0L && nowWall < prev) {
                usageTracker.onWallClockJumpBack()
            }
            val from = if (prev <= 0L || nowWall - prev > 3_600_000L || nowWall < prev) {
                (nowWall - 86_400_000L).coerceAtLeast(0L)
            } else {
                (prev - 2_000L).coerceAtLeast(0L)
            }
            val events = manager.queryEvents(from, nowWall) ?: return
            val ev = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val kind = when {
                    ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED) ->
                        RuntimeWhitelistVerifier.UsageEventKind.RESUMED
                    ev.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ev.eventType == UsageEvents.Event.ACTIVITY_PAUSED) ->
                        RuntimeWhitelistVerifier.UsageEventKind.PAUSED
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && ev.eventType == UsageEvents.Event.ACTIVITY_STOPPED ->
                        RuntimeWhitelistVerifier.UsageEventKind.STOPPED
                    else -> null
                } ?: continue
                val ageMs = (nowWall - ev.timeStamp).coerceAtLeast(0L)
                val eventElapsed = (nowElapsed - ageMs).coerceAtLeast(1L)
                usageTracker.onEvent(
                    pkg = ev.packageName,
                    className = ev.className,
                    kind = kind,
                    eventWallMs = ev.timeStamp,
                    eventElapsedMs = eventElapsed,
                    isIgnored = { p, cls ->
                        p == selfPkg ||
                            accessControl.isTransientPackage(p) ||
                            accessControl.isTransientClassName(cls) ||
                            isInputMethod(ctx, p)
                    }
                )
            }
            lastUsageQueriedWallMs = nowWall
        } catch (_: Throwable) {
        }
    }

    /** 兼容已发布的 v0.7.8（versionCode=87）底座：Android 5/6 若会话安装未弹窗即被 ROM 秒拒，由热更兜底拉起 ACTION_VIEW。 */
    fun onBroadcast(context: Context, slot: String, intent: Intent?): Boolean {
        val k = kernelRef ?: return false
        if (slot != "install_result" || intent == null || k.env.localOnly) return false
        if (k.env.versionCode != 87 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) return false
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (sessionId > 0) lastPendingInstallSessionId = sessionId
            return false
        }
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().uppercase(Locale.US)
        val rejected = msg.contains("INSTALL_FAILED_USER_RESTRICTED") ||
            msg.contains("INSTALL_CANCELED_BY_USER") ||
            status == PackageInstaller.STATUS_FAILURE_ABORTED ||
            status == PackageInstaller.STATUS_FAILURE_BLOCKED
        if (!rejected || (sessionId > 0 && (sessionId == lastPendingInstallSessionId || sessionId == lastFallbackInstallSessionId))) {
            return false
        }
        val apk = File(context.cacheDir, "updates/update.apk")
        if (!apk.isFile || apk.length() <= 0L) return false
        val extDir = try { context.externalCacheDir } catch (_: Throwable) { null }
        val target = if (extDir != null && (extDir.exists() || extDir.mkdirs())) {
            val shared = File(extDir, "studyontv-update.apk")
            val copied = runCatching {
                apk.inputStream().use { i -> shared.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
                shared.setReadable(true, false)
                shared.length() == apk.length()
            }.getOrDefault(false)
            if (copied) shared else apk
        } else apk
        if (target === apk) {
            runCatching { context.cacheDir.setExecutable(true, false); apk.parentFile?.setExecutable(true, false); apk.setReadable(true, false) }
        }
        return try {
            if (sessionId > 0) lastFallbackInstallSessionId = sessionId
            val viewIntent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.fromFile(target), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(viewIntent)
            k.log("warn", "RuntimeInstall", "v0.7.8 legacy api=${Build.VERSION.SDK_INT} session rejected (status=$status), fell back to ACTION_VIEW")
            true
        } catch (t: Throwable) {
            k.log("warn", "RuntimeInstall", "legacy ACTION_VIEW fallback failed: ${t.javaClass.simpleName}")
            false
        }
    }

    private class RuntimeInfoActivityDelegate(private val activity: Activity) : OsActivityDelegate {
        override fun onCreate(savedInstanceState: Bundle?) {
            val d = activity.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val root = ScrollView(activity).apply { setBackgroundColor(Color.parseColor("#0F1218")) }
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(28), dp(24), dp(28))
            }
            val title = TextView(activity).apply {
                text = "软件内核运行状态"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                paint.isFakeBoldText = true
            }
            val detail = TextView(activity).apply {
                text = inspectOsStateJson().toString(2)
                setTextColor(Color.parseColor("#C7D2E2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(14), 0, dp(18))
            }
            val closeBtn = Button(activity).apply {
                text = "关闭"
                isFocusable = true
                setOnClickListener { activity.finish() }
            }
            col.addView(title)
            col.addView(detail)
            col.addView(closeBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END
            })
            root.addView(col)
            activity.setContentView(root)
            closeBtn.requestFocus()
        }
    }
}
