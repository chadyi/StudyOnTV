package com.studyontv.parent.runtime

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.studyontv.parent.host.ParentActivityDelegate
import com.studyontv.parent.host.ParentOsKernel
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 家长端局域网控制台软件实现（完全运行在 `:parent-runtime`，可独立热更）：
 * 接管 DeviceConsoleActivity 的全部 WebView、文件选择器、下载分享、外链跳转、置顶/移除设备与 JS 桥接。
 */
class ParentConsoleDelegate(
    private val activity: Activity,
    private val kernel: ParentOsKernel,
    private val bridgeHandler: (action: String, payloadJson: String, deviceJson: String) -> String?
) : ParentActivityDelegate {

    companion object {
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_DEVICE_NAME = "device_name"
        const val EXTRA_IP = "ip"
        const val EXTRA_PORT = "port"
        const val EXTRA_SCHEME = "scheme"
        private const val REQ_FILE_CHOOSER = 4101
        private const val PREF_DEVICES = "sotv_parent_devices"
        private const val KEY_DEVICES = "devices_v1"

        fun resolveFileChooserMimeType(acceptTypes: Array<String>?): String {
            val tokens = acceptTypes.orEmpty()
                .flatMap { it.split(',') }
                .map { it.trim().lowercase(Locale.US) }
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return "*/*"
            val imageExts = setOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".heic", ".heif", ".svg")
            val audioExts = setOf(".mp3", ".wav", ".m4a", ".aac", ".ogg", ".flac", ".opus")
            val videoExts = setOf(".mp4", ".webm", ".mkv", ".mov", ".m4v")
            return when {
                tokens.all { it.startsWith("image/") || it in imageExts } -> "image/*"
                tokens.all { it.startsWith("audio/") || it in audioExts } -> "audio/*"
                tokens.all { it.startsWith("video/") || it in videoExts } -> "video/*"
                else -> "*/*"
            }
        }

        fun isSameConsoleOrigin(uri: Uri?, scheme: String, expectedHost: String, expectedPort: Int): Boolean {
            if (uri == null) return false
            val s = uri.scheme?.lowercase(Locale.US).orEmpty()
            val port = when {
                uri.port > 0 -> uri.port
                s == "https" -> 443
                s == "http" -> 80
                else -> -1
            }
            return s == scheme && uri.host.equals(expectedHost.trim('[', ']'), ignoreCase = true) && port == expectedPort
        }

        fun buildBaseUrl(scheme: String, ip: String, port: Int): String {
            val cleanScheme = if (scheme.equals("https", ignoreCase = true)) "https" else "http"
            val defaultPort = if (cleanScheme == "https") 443 else 80
            val fmtIp = if (ip.contains(':') && !ip.startsWith("[")) "[$ip]" else ip
            val hostPart = if (port == defaultPort) fmtIp else "$fmtIp:$port"
            return "$cleanScheme://$hostPart"
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private var webView: WebView? = null
    private var topBar: LinearLayout? = null
    private var progressBar: ProgressBar? = null
    private var offlineBox: LinearLayout? = null
    private var offlineReason: TextView? = null
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private var deviceId = ""
    private var deviceName = ""
    private var targetIp = ""
    private var targetPort = 8099
    private var targetScheme = "http"
    private var baseUrl = ""
    private var adminUrl = ""
    @Volatile private var currentMainUrl = ""

    private fun isOriginTrusted(): Boolean {
        val url = currentMainUrl
        if (url.isBlank()) return false
        return isSameConsoleOrigin(Uri.parse(url), targetScheme, targetIp, targetPort)
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()
    private fun isDark(): Boolean =
        (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val intent = activity.intent
        val rawIp = intent?.getStringExtra(EXTRA_IP).orEmpty().trim()
        val rawScheme = intent?.getStringExtra(EXTRA_SCHEME).orEmpty().lowercase(Locale.US).let { if (it == "https") "https" else "http" }
        val rawPort = intent?.getIntExtra(EXTRA_PORT, if (rawScheme == "https") 443 else 8099) ?: 8099
        val fmtRawIp = if (rawIp.contains(':') && !rawIp.startsWith("[")) "[$rawIp]" else rawIp
        val candidate = "$rawScheme://${if (rawPort == if (rawScheme == "https") 443 else 80) fmtRawIp else "$fmtRawIp:$rawPort"}"
        val parsed = ParentHomeRuntimeView.parseManualHost(candidate, kernel.env.localOnly)
        if (parsed == null) {
            Toast.makeText(activity, "无效的设备地址", Toast.LENGTH_SHORT).show()
            activity.finish()
            return
        }
        targetIp = parsed.first
        targetPort = parsed.second
        targetScheme = parsed.third
        baseUrl = buildBaseUrl(targetScheme, targetIp, targetPort)
        adminUrl = "$baseUrl/admin/"
        currentMainUrl = adminUrl
        deviceId = intent?.getStringExtra(EXTRA_DEVICE_ID).orEmpty().ifBlank { "$targetIp:$targetPort" }
        deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME).orEmpty().ifBlank { targetIp }

        buildLayout()
        configureWebView()
        kernel.log("info", "ParentConsole", "open url=$adminUrl device=$deviceName")
        val savedToken = kernel.bridge.getSessionToken(deviceId)
        if (savedToken.isNotBlank() && !kernel.env.localOnly) {
            io.execute { try { kernel.bridge.triggerDeviceUpdateCheck(baseUrl, savedToken) } catch (_: Throwable) { } }
        }
        webView?.loadUrl(adminUrl)
    }

    private fun buildLayout() {
        val dark = isDark()
        val bg = if (dark) Color.parseColor("#0D1017") else Color.parseColor("#F6F7FB")
        val surface = if (dark) Color.parseColor("#161B26") else Color.WHITE
        val text = if (dark) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A")
        val muted = if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
        val accent = Color.parseColor("#3B82F6")

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            fitsSystemWindows = true
        }
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(surface)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        topBar = bar
        bar.addView(TextView(activity).apply {
            this.text = "‹ 返回"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(4), dp(4), dp(10), dp(4))
            setOnClickListener { activity.finish() }
        })
        bar.addView(TextView(activity).apply {
            this.text = deviceName
            setTextColor(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            paint.isFakeBoldText = true
            maxLines = 1
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(TextView(activity).apply {
            this.text = "复制地址"
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { kernel.bridge.copyToClipboard(activity, "StudyOnTV Admin", adminUrl, "已复制 $adminUrl") }
        })
        bar.addView(TextView(activity).apply {
            this.text = "刷新"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener { hideOffline(); webView?.reload() }
        })
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val pb = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        progressBar = pb
        root.addView(pb, LinearLayout.LayoutParams(MATCH_PARENT, dp(2)))

        val container = FrameLayout(activity)
        val wv = WebView(activity).apply { setBackgroundColor(bg) }
        webView = wv
        container.addView(wv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val offline = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            visibility = View.GONE
        }
        offlineBox = offline
        offline.addView(TextView(activity).apply {
            this.text = "暂时连不上设备"
            setTextColor(text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            paint.isFakeBoldText = true
        })
        val reasonView = TextView(activity).apply {
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(18))
        }
        offlineReason = reasonView
        offline.addView(reasonView)
        val btnW = minOf((activity.resources.displayMetrics.widthPixels - dp(56)).coerceAtLeast(dp(180)), dp(280))
        val redText = if (dark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
        val redSoft = if (dark) Color.parseColor("#450A0A") else Color.parseColor("#FEF2F2")
        offline.addView(TextView(activity).apply {
            this.text = "重新连接"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            minHeight = dp(46)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(btnW, WRAP_CONTENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { hideOffline(); webView?.loadUrl(adminUrl) }
        })
        offline.addView(TextView(activity).apply {
            this.text = "移除设备"
            setTextColor(redText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            minHeight = dp(46)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(redSoft)
            }
            layoutParams = LinearLayout.LayoutParams(btnW, WRAP_CONTENT).apply { topMargin = dp(10) }
            isClickable = true
            isFocusable = true
            setOnClickListener { performRemoveDevice() }
        })
        container.addView(offline, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        root.addView(container, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        activity.setContentView(root)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val wv = webView ?: return
        CookieManager.getInstance().setAcceptCookie(true)
        wv.addJavascriptInterface(ConsoleJsBridge(), "StudyOnTVParent")
        wv.addJavascriptInterface(object {
            @JavascriptInterface
            fun copyText(text: String?): Boolean {
                val value = text.orEmpty()
                if (value.isEmpty()) return false
                activity.runOnUiThread { kernel.bridge.copyToClipboard(activity, "StudyOnTV", value, "已复制") }
                return true
            }
        }, "SOTVNative")
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            // 禁止 Android WebView 在局部元素超宽时自动拉宽布局视口，避免抽屉/弹窗向右下方溢出
            loadWithOverviewMode = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (!url.isNullOrBlank()) currentMainUrl = url
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) currentMainUrl = url
                super.onPageFinished(view, url)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (!url.isNullOrBlank()) currentMainUrl = url
                super.doUpdateVisitedHistory(view, url, isReload)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = handleNav(request.url)
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = handleNav(Uri.parse(url))

            private fun handleNav(uri: Uri?): Boolean {
                if (isSameConsoleOrigin(uri, targetScheme, targetIp, targetPort)) return false
                val scheme = uri?.scheme?.lowercase(Locale.US).orEmpty()
                if (scheme == "http" || scheme == "https") {
                    kernel.bridge.openUrl(activity, uri.toString())
                }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error.description?.toString().orEmpty() else ""
                    showOffline(desc)
                }
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M &&
                    (failingUrl.isNullOrEmpty() || failingUrl == view.url)
                ) {
                    showOffline(description.orEmpty())
                }
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progressBar?.progress = newProgress
                progressBar?.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val src = consoleMessage.sourceId().orEmpty().substringBefore('?').substringAfterLast('/')
                    kernel.log("warn", "WebJS", "$src:${consoleMessage.lineNumber()} ${consoleMessage.message().orEmpty().take(300)}")
                }
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                val allowMultiple = fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                val mimeType = resolveFileChooserMimeType(fileChooserParams.acceptTypes)
                val openDoc = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mimeType
                    if (allowMultiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                val getContent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mimeType
                    if (allowMultiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                val fallback = try { fileChooserParams.createIntent() } catch (_: Exception) { null }
                for (candidate in listOfNotNull(openDoc, getContent, fallback)) {
                    try {
                        @Suppress("DEPRECATION")
                        activity.startActivityForResult(candidate, REQ_FILE_CHOOSER)
                        return true
                    } catch (_: Exception) { }
                }
                pendingFileCallback = null
                Toast.makeText(activity, "打不开文件选择器，请复制网址到浏览器导入", Toast.LENGTH_LONG).show()
                return false
            }

            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                AlertDialog.Builder(activity).setMessage(message)
                    .setPositiveButton("知道了") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }

            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                AlertDialog.Builder(activity).setMessage(message)
                    .setPositiveButton("确定") { _, _ -> result.confirm() }
                    .setNegativeButton("取消") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }

            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
                val input = EditText(activity).apply { setText(defaultValue.orEmpty()) }
                AlertDialog.Builder(activity).setMessage(message).setView(input)
                    .setPositiveButton("确定") { _, _ -> result.confirm(input.text?.toString().orEmpty()) }
                    .setNegativeButton("取消") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }.show()
                return true
            }
        }
        wv.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (!url.startsWith("$baseUrl/")) {
                Toast.makeText(activity, "请更新后台后重新导出", Toast.LENGTH_SHORT).show()
                return@DownloadListener
            }
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val token = kernel.bridge.getSessionToken(deviceId)
            val isPrivate = ParentHomeRuntimeView.parseManualHost("$targetIp:$targetPort", localOnly = true) != null
            io.execute {
                ParentFileExporter.downloadHttpAndShare(activity, url, token, fileName, userAgent, isPrivate)
            }
        })
    }

    private fun showOffline(reason: String) {
        activity.runOnUiThread {
            topBar?.visibility = View.VISIBLE
            offlineReason?.text = reason.ifBlank { "请确认手机与设备在同一个 Wi-Fi 下" }
            offlineBox?.visibility = View.VISIBLE
        }
    }

    private fun hideOffline() {
        offlineBox?.visibility = View.GONE
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_FILE_CHOOSER) return
        val cb = pendingFileCallback
        pendingFileCallback = null
        if (cb == null) return
        if (resultCode != Activity.RESULT_OK || data == null) {
            cb.onReceiveValue(null)
            return
        }
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { uris.add(it) }
        } else {
            data.data?.let { uris.add(it) }
        }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    override fun onBackPressed(): Boolean {
        val wv = webView ?: return false
        if (offlineBox?.visibility != View.VISIBLE && wv.canGoBack()) {
            wv.goBack()
            return true
        }
        return false
    }

    override fun onPause() {
        try { CookieManager.getInstance().flush() } catch (_: Exception) { }
    }

    override fun onDestroy() {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        io.shutdownNow()
        webView?.let { wv ->
            try { wv.stopLoading(); wv.destroy() } catch (_: Exception) { }
        }
        webView = null
    }

    private fun mutateSavedDevices(mutator: (JSONArray) -> JSONArray): JSONArray {
        val sp = kernel.appContext.getSharedPreferences(PREF_DEVICES, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_DEVICES, "[]").orEmpty()
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val next = mutator(arr)
        sp.edit().putString(KEY_DEVICES, next.toString()).apply()
        return next
    }

    private fun findSavedDeviceJson(): JSONObject? {
        val sp = kernel.appContext.getSharedPreferences(PREF_DEVICES, Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString(KEY_DEVICES, "[]").orEmpty()) } catch (_: Exception) { JSONArray() }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("id") == deviceId) return obj
        }
        return null
    }

    private fun performRemoveDevice() {
        mutateSavedDevices { arr ->
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optString("id") != deviceId) out.put(obj)
            }
            out
        }
        kernel.bridge.saveSessionToken(deviceId, "")
        Toast.makeText(activity, "已移除设备", Toast.LENGTH_SHORT).show()
        activity.finish()
    }

    private inner class ConsoleJsBridge {
        @JavascriptInterface
        fun getSavedToken(): String {
            if (!isOriginTrusted()) return ""
            return kernel.bridge.getSessionToken(deviceId)
        }

        @JavascriptInterface
        fun saveToken(token: String?) {
            if (!isOriginTrusted()) return
            val clean = token.orEmpty()
            kernel.bridge.saveSessionToken(deviceId, clean)
            if (clean.isNotBlank() && !kernel.env.localOnly) {
                io.execute { try { kernel.bridge.triggerDeviceUpdateCheck(baseUrl, clean) } catch (_: Throwable) { } }
            }
        }

        @JavascriptInterface
        fun runtimeCall(action: String?, payloadJson: String?): String {
            if (!isOriginTrusted()) return """{"ok":false,"error":"forbidden_origin"}"""
            val act = action.orEmpty()
            if (ParentFileExporter.isExportAction(act)) {
                return ParentFileExporter.handleAction(activity, act, payloadJson.orEmpty())
            }
            val devJson = findSavedDeviceJson()?.toString() ?: "{}"
            return bridgeHandler(act, payloadJson.orEmpty(), devJson).orEmpty()
        }

        @JavascriptInterface
        fun closeConsole() {
            if (!isOriginTrusted()) return
            activity.runOnUiThread { activity.finish() }
        }

        @JavascriptInterface
        fun setNativeTopBarVisible(visible: Boolean) {
            if (!isOriginTrusted()) return
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    topBar?.visibility = if (visible) View.VISIBLE else View.GONE
                }
            }
        }

        @JavascriptInterface
        fun openAdbFix() {
            if (!isOriginTrusted()) return
            activity.runOnUiThread {
                val isTv = findSavedDeviceJson()?.optBoolean("isTv", true) != false
                kernel.bridge.openAdbWizard(activity, targetIp, fixOnly = true, flavor = if (isTv) "tv" else "mobile")
            }
        }

        @JavascriptInterface
        fun openAdbInstall() {
            if (!isOriginTrusted()) return
            activity.runOnUiThread {
                val isTv = findSavedDeviceJson()?.optBoolean("isTv", true) != false
                kernel.bridge.openAdbWizard(activity, targetIp, fixOnly = false, flavor = if (isTv) "tv" else "mobile")
            }
        }

        @JavascriptInterface
        fun isPinned(): Boolean {
            if (!isOriginTrusted()) return false
            return findSavedDeviceJson()?.optBoolean("pinned", false) == true
        }

        @JavascriptInterface
        fun togglePin(): Boolean {
            if (!isOriginTrusted()) return false
            var nowPinned = false
            mutateSavedDevices { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("id") == deviceId) {
                        nowPinned = !obj.optBoolean("pinned", false)
                        obj.put("pinned", nowPinned)
                    }
                }
                arr
            }
            return nowPinned
        }

        @JavascriptInterface
        fun removeDevice() {
            if (!isOriginTrusted()) return
            activity.runOnUiThread { performRemoveDevice() }
        }
    }
}
