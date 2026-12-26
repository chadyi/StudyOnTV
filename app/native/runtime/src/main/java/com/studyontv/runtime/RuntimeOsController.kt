package com.studyontv.runtime

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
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
    @Volatile private var lastPendingInstallSessionId: Int = -1
    @Volatile private var lastFallbackInstallSessionId: Int = -1

    fun attach(kernel: OsKernel) {
        kernelRef = kernel
    }

    fun detach() {
        kernelRef = null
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
    fun createActivityDelegate(slot: String, activity: Activity): OsActivityDelegate? {
        if (slot == "proxy:runtime_info") return RuntimeInfoActivityDelegate(activity)
        return null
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
