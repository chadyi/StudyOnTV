package com.studyontv.parent

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 家长端首页：
 * 1. 自动扫描并记住家里运行「题了个题」的电视与平板（支持按 deviceId 自动跟进 IP 变化）；
 * 2. 一键打开任意设备的 `/admin/` 家长管理后台；
 * 3. 一键进入「无线 ADB 一键装电视 / 修权限」向导；
 * 4. 支持手动输入局域网 IP 探测与复制电脑管理网址。
 */
class ParentHomeActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val scanning = AtomicBoolean(false)

    private lateinit var p: ParentUi.Palette
    private lateinit var pullRefresh: ParentPullRefreshLayout
    private lateinit var subtitleView: TextView
    private lateinit var scanStatusView: TextView
    private lateinit var updateBannerSlot: LinearLayout
    private lateinit var deviceListContainer: LinearLayout

    private var devices: List<DeviceStore.SavedDevice> = emptyList()
    private var onlineIds: Set<String> = emptySet()
    private var lastRenderKey: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ParentDiag.init(this)
        p = ParentUi.palette(this)
        ParentUi.applySystemBars(this, p)
        devices = DeviceStore.load(this)
        setContentView(buildContentView())
        renderDevices()
        triggerLanScan()
        checkAppUpdate()
    }

    override fun onResume() {
        super.onResume()
        devices = DeviceStore.load(this)
        updateNetworkSubtitle()
        renderDevices()
        ParentDebugFab.attach(this, { "parent-home" })
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun buildContentView(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(p.bg)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = ParentUi.dp(this@ParentHomeActivity, 16)
            setPadding(pad, ParentUi.dp(this@ParentHomeActivity, 16), pad, ParentUi.dp(this@ParentHomeActivity, 28))
        }
        scroll.addView(root)

        // 顶部标题栏：左侧「题了个题 + 版本号」，右侧「添加设备」直达无线安装
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "题了个题"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textPrimary)
        })
        titleRow.addView(ParentUi.spacer(this, 1, 8))
        titleRow.addView(ParentUi.badge(this, "v${BuildConfig.VERSION_NAME}", p.surfaceAlt, p.textMuted).apply {
            isClickable = true
            setOnClickListener { ParentDiag.showMenuDialog(this@ParentHomeActivity) }
        })
        titleCol.addView(titleRow)
        subtitleView = TextView(this).apply {
            textSize = 12.5f
            setTextColor(p.textMuted)
            setPadding(0, ParentUi.dp(this@ParentHomeActivity, 2), 0, 0)
        }
        titleCol.addView(subtitleView)
        header.addView(titleCol)
        header.addView(ParentUi.tintedButton(this, p.accentSoft, p.accentText, "添加设备") {
            openAdbWizard(prefillIp = null, fixOnly = false)
        })
        root.addView(header)
        updateNetworkSubtitle()

        updateBannerSlot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, ParentUi.dp(this@ParentHomeActivity, 12), 0, 0)
        }
        root.addView(updateBannerSlot)

        // 设备列表标题 & 在线计数
        val listHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ParentUi.dp(this@ParentHomeActivity, 2), ParentUi.dp(this@ParentHomeActivity, 18), 0, ParentUi.dp(this@ParentHomeActivity, 8))
        }
        listHeader.addView(TextView(this).apply {
            text = "设备"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        scanStatusView = TextView(this).apply {
            textSize = 12f
            setTextColor(p.textMuted)
        }
        listHeader.addView(scanStatusView)
        root.addView(listHeader)

        deviceListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(deviceListContainer)

        pullRefresh = ParentPullRefreshLayout(this, p, scroll) {
            triggerLanScan(fromPull = true)
        }
        return pullRefresh
    }

    private fun updateNetworkSubtitle() {
        val ips = LanNet.localPrivateIpv4Addresses()
        if (ips.isEmpty()) {
            subtitleView.text = "未连接 Wi-Fi"
            subtitleView.visibility = View.VISIBLE
        } else {
            subtitleView.text = ""
            subtitleView.visibility = View.GONE
        }
    }

    private fun checkAppUpdate() {
        ParentUpdater.check(this, forceRefresh = false) { info, _ ->
            if (info == null || ParentUpdater.isDismissed(this, info.version)) return@check
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                updateBannerSlot.removeAllViews()
                updateBannerSlot.addView(ParentUpdater.buildUpdateCard(this, p, info) {
                    updateBannerSlot.removeAllViews()
                    updateBannerSlot.visibility = View.GONE
                })
                updateBannerSlot.visibility = View.VISIBLE
            }
        }
    }

    private fun triggerLanScan(fromPull: Boolean = false) {
        if (!scanning.compareAndSet(false, true)) {
            if (fromPull) runOnUiThread { pullRefresh.setRefreshing(false) }
            return
        }
        runOnUiThread {
            scanStatusView.text = "寻找设备中…"
            if (devices.isEmpty()) {
                lastRenderKey = ""
                renderDevices()
            }
        }
        io.execute {
            try {
                val res = ParentLanScanner.scan(this) { merged, liveIds ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        devices = merged
                        onlineIds = liveIds
                        scanStatusView.text = if (liveIds.isNotEmpty()) "在线 ${liveIds.size} 台" else "寻找设备中…"
                        renderDevices()
                    }
                }
                ParentDiag.info("LanScan", "udp=${res.udpCount} mdns=${res.mdnsCount} live=${res.liveIds.size} total=${res.merged.size}")
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    devices = res.merged
                    onlineIds = res.liveIds
                    scanStatusView.text = when {
                        res.liveIds.isNotEmpty() -> "在线 ${res.liveIds.size} 台"
                        res.merged.isNotEmpty() -> "共 ${res.merged.size} 台"
                        else -> ""
                    }
                    updateNetworkSubtitle()
                    lastRenderKey = ""
                    renderDevices()
                    pullRefresh.setRefreshing(false)
                }
            } catch (e: Exception) {
                ParentDiag.warn("LanScan", "scan failed: ${e.javaClass.simpleName} ${e.message}")
                runOnUiThread {
                    scanStatusView.text = ""
                    lastRenderKey = ""
                    renderDevices()
                    pullRefresh.setRefreshing(false)
                }
            } finally {
                scanning.set(false)
            }
        }
    }

    private fun renderDevices() {
        val isScanning = scanning.get()
        val key = "$isScanning|" + devices.joinToString("|") { d ->
            "${d.id}:${d.name}:${d.host}:${d.version}:${d.questions}:${d.pinned}:${d.id in onlineIds}:${DeviceStore.hasSessionToken(this, d.id)}"
        }
        if (key == lastRenderKey && deviceListContainer.childCount > 0) return
        lastRenderKey = key
        deviceListContainer.removeAllViews()
        if (devices.isEmpty()) {
            val emptyCard = ParentUi.card(this, p, paddingDp = 24).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            emptyCard.addView(TextView(this).apply {
                text = if (isScanning) "寻找设备中…" else "暂未找到设备"
                textSize = 15f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (isScanning) p.textSecondary else p.textPrimary)
            })
            if (!isScanning) {
                emptyCard.addView(ParentUi.spacer(this, 12))
                emptyCard.addView(ParentUi.tintedButton(this, p.surfaceAlt, p.textSecondary, "手动输入 IP") {
                    showManualAddDialog()
                })
            }
            deviceListContainer.addView(emptyCard)
            return
        }

        val groupCard = ParentUi.groupedContainer(this, p)
        for ((idx, dev) in devices.withIndex()) {
            if (idx > 0) groupCard.addView(ParentUi.hairline(this, p, insetStartDp = 16))
            groupCard.addView(buildDeviceRow(dev))
        }
        deviceListContainer.addView(groupCard)
    }

    private fun buildDeviceRow(dev: DeviceStore.SavedDevice): View {
        val isOnline = dev.id in onlineIds
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val ph = ParentUi.dp(this@ParentHomeActivity, 16)
            val pv = ParentUi.dp(this@ParentHomeActivity, 14)
            setPadding(ph, pv, ph, pv)
            background = ParentUi.roundedBg(this@ParentHomeActivity, android.graphics.Color.TRANSPARENT, radiusDp = 12, clickable = true)
            isClickable = true
            isFocusable = true
            setOnClickListener { openDeviceConsole(dev) }
        }

        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameLine.addView(TextView(this).apply {
            text = dev.name
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textPrimary)
        })
        nameLine.addView(ParentUi.spacer(this, 1, 8))
        nameLine.addView(
            ParentUi.badge(
                this,
                if (isOnline) "在线" else "离线",
                if (isOnline) p.greenSoft else p.surfaceAlt,
                if (isOnline) p.green else p.textMuted
            )
        )
        if (dev.pinned) {
            nameLine.addView(ParentUi.spacer(this, 1, 6))
            nameLine.addView(ParentUi.badge(this, "置顶", p.amberSoft, p.amber))
        }
        titleWrap.addView(nameLine)

        val metaParts = ArrayList<String>()
        metaParts.add(if (dev.isTv) "电视" else "平板/手机")
        if (dev.version.isNotBlank()) metaParts.add("v${dev.version}")
        if (dev.questions > 0) metaParts.add("${dev.questions} 题")
        titleWrap.addView(TextView(this).apply {
            text = metaParts.joinToString(" · ")
            textSize = 12.5f
            setTextColor(p.textMuted)
            setPadding(0, ParentUi.dp(this@ParentHomeActivity, 4), 0, 0)
        })
        row.addView(titleWrap)

        row.addView(TextView(this).apply {
            text = "›"
            textSize = 20f
            setTextColor(p.textMuted)
            setPadding(ParentUi.dp(this@ParentHomeActivity, 8), 0, 0, 0)
        })

        return row
    }

    private fun showManualAddDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = ParentUi.dp(this@ParentHomeActivity, 20)
            setPadding(pad, ParentUi.dp(this@ParentHomeActivity, 10), pad, 0)
        }
        val input = EditText(this).apply {
            hint = if (BuildConfig.LOCAL_ONLY) "192.168.1.88" else "IP 或域名，如 192.168.1.88"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle("添加设备")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("连接") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                val parsed = LanNet.parseManualHost(raw, LanNet.DEFAULT_HTTP_PORT)
                if (parsed == null) {
                    val tip = if (BuildConfig.LOCAL_ONLY) "仅支持局域网 IP" else "请输入有效 IP 或域名"
                    Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
                } else {
                    probeSingleHost(parsed.baseUrl, openOnSuccess = true)
                }
            }
            .show()
    }

    private fun probeSingleHost(rawHost: String, openOnSuccess: Boolean) {
        val parsed = LanNet.parseManualHost(rawHost, LanNet.DEFAULT_HTTP_PORT) ?: return
        Toast.makeText(this, "正在连接 ${parsed.host}…", Toast.LENGTH_SHORT).show()
        io.execute {
            val found = LanNet.probeHelloTarget(parsed, timeoutMs = 4000)
            runOnUiThread {
                if (found != null) {
                    devices = DeviceStore.recordDiscovered(this, listOf(found))
                    onlineIds = onlineIds + found.id
                    renderDevices()
                    Toast.makeText(this, "已连上「${found.name}」", Toast.LENGTH_SHORT).show()
                    if (openOnSuccess) {
                        devices.firstOrNull { it.id == found.id }?.let { openDeviceConsole(it) }
                    }
                } else {
                    Toast.makeText(
                        this,
                        "连不上 ${parsed.host}，请确认设备已打开「题了个题」",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun openDeviceConsole(dev: DeviceStore.SavedDevice) {
        startActivity(
            Intent(this, DeviceConsoleActivity::class.java)
                .putExtra(DeviceConsoleActivity.EXTRA_DEVICE_ID, dev.id)
                .putExtra(DeviceConsoleActivity.EXTRA_DEVICE_NAME, dev.name)
                .putExtra(DeviceConsoleActivity.EXTRA_IP, dev.ip)
                .putExtra(DeviceConsoleActivity.EXTRA_PORT, dev.port)
                .putExtra(DeviceConsoleActivity.EXTRA_SCHEME, dev.scheme)
        )
    }

    private fun openAdbWizard(prefillIp: String?, fixOnly: Boolean) {
        startActivity(
            Intent(this, AdbWizardActivity::class.java)
                .putExtra(AdbWizardActivity.EXTRA_PREFILL_IP, prefillIp.orEmpty())
                .putExtra(AdbWizardActivity.EXTRA_FIX_ONLY, fixOnly)
        )
    }
}
