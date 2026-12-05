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
import android.widget.PopupMenu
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
    private lateinit var subtitleView: TextView
    private lateinit var scanStatusView: TextView
    private lateinit var scanBtn: TextView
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
        triggerLanScan(silent = false)
        checkAppUpdate()
    }

    override fun onResume() {
        super.onResume()
        devices = DeviceStore.load(this)
        updateNetworkSubtitle()
        renderDevices()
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
            setPadding(pad, ParentUi.dp(this@ParentHomeActivity, 18), pad, ParentUi.dp(this@ParentHomeActivity, 28))
        }
        scroll.addView(root)

        // 顶部标题栏
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "题了个题"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textPrimary)
        })
        subtitleView = TextView(this).apply {
            textSize = 12.5f
            setTextColor(p.textMuted)
            setPadding(0, ParentUi.dp(this@ParentHomeActivity, 2), 0, 0)
        }
        titleCol.addView(subtitleView)
        header.addView(titleCol)
        if (ParentDebugCapture.isEnabled()) {
            header.addView(ParentUi.badge(this, "Debug", p.accentSoft, p.accentText).apply {
                isClickable = true
                setOnClickListener { ParentDebugCapture.captureAndAnnotate(this@ParentHomeActivity, "parent-home") }
            })
            header.addView(ParentUi.spacer(this, 1, 6))
        }
        header.addView(ParentUi.badge(this, "v${BuildConfig.VERSION_NAME}", p.surfaceAlt, p.textMuted).apply {
            isClickable = true
            setOnClickListener { ParentDiag.showMenuDialog(this@ParentHomeActivity) }
        })
        root.addView(header)
        updateNetworkSubtitle()

        updateBannerSlot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, ParentUi.dp(this@ParentHomeActivity, 12), 0, 0)
        }
        root.addView(updateBannerSlot)

        root.addView(ParentUi.spacer(this, 16))

        // 顶部快捷操作栏：扫描 / 添加 / 无线安装，设备分组列表紧跟在下方首屏可见
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        scanBtn = ParentUi.secondaryButton(this, p, "扫描设备") {
            triggerLanScan(silent = false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        actionsRow.addView(scanBtn)
        actionsRow.addView(ParentUi.spacer(this, heightDp = 1, widthDp = 8))
        actionsRow.addView(ParentUi.secondaryButton(this, p, "添加设备") {
            showManualAddDialog()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        actionsRow.addView(ParentUi.spacer(this, heightDp = 1, widthDp = 8))
        actionsRow.addView(ParentUi.primaryButton(this, p, "无线安装") {
            openAdbWizard(prefillIp = null, fixOnly = false)
        }.apply {
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(actionsRow)

        // 设备列表标题 & 扫描状态
        val listHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ParentUi.dp(this@ParentHomeActivity, 2), ParentUi.dp(this@ParentHomeActivity, 16), 0, ParentUi.dp(this@ParentHomeActivity, 8))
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

        return scroll
    }

    private fun updateNetworkSubtitle() {
        val ips = LanNet.localPrivateIpv4Addresses()
        subtitleView.text = if (ips.isNotEmpty()) "本机 ${ips.first()}" else "未连接 Wi-Fi"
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

    private fun triggerLanScan(silent: Boolean) {
        if (!scanning.compareAndSet(false, true)) return
        runOnUiThread {
            scanBtn.text = "扫描中…"
            scanBtn.isEnabled = false
            scanStatusView.text = "扫描中…"
        }
        io.execute {
            try {
                val res = ParentLanScanner.scan(this) { merged, liveIds ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        devices = merged
                        onlineIds = liveIds
                        scanStatusView.text = "扫描中 · 在线 ${liveIds.size} 台"
                        renderDevices()
                    }
                }
                ParentDiag.info("LanScan", "udp=${res.udpCount} mdns=${res.mdnsCount} live=${res.liveIds.size} total=${res.merged.size}")
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    devices = res.merged
                    onlineIds = res.liveIds
                    scanBtn.text = "扫描设备"
                    scanBtn.isEnabled = true
                    scanStatusView.text = when {
                        res.liveIds.isNotEmpty() -> "在线 ${res.liveIds.size} 台"
                        res.merged.isNotEmpty() -> "共 ${res.merged.size} 台"
                        else -> ""
                    }
                    updateNetworkSubtitle()
                    renderDevices()
                    if (!silent && res.liveIds.isEmpty() && res.merged.isEmpty()) {
                        Toast.makeText(this, "未发现设备，可手动添加或无线安装", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                ParentDiag.warn("LanScan", "scan failed: ${e.javaClass.simpleName} ${e.message}")
                runOnUiThread {
                    scanBtn.text = "扫描设备"
                    scanBtn.isEnabled = true
                    scanStatusView.text = "扫描中断"
                }
            } finally {
                scanning.set(false)
            }
        }
    }

    private fun renderDevices() {
        val key = devices.joinToString("|") { d ->
            "${d.id}:${d.name}:${d.host}:${d.version}:${d.questions}:${d.pinned}:${d.id in onlineIds}:${DeviceStore.hasSessionToken(this, d.id)}"
        }
        if (key == lastRenderKey && deviceListContainer.childCount > 0) return
        lastRenderKey = key
        deviceListContainer.removeAllViews()
        if (devices.isEmpty()) {
            val emptyCard = ParentUi.card(this, p, paddingDp = 16)
            emptyCard.addView(TextView(this).apply {
                text = "暂无已连接设备"
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(p.textPrimary)
            })
            emptyCard.addView(TextView(this).apply {
                text = "电视打开「题了个题」后点上方「扫描设备」，未装机可点「无线安装」"
                textSize = 13f
                setTextColor(p.textMuted)
                setPadding(0, ParentUi.dp(this@ParentHomeActivity, 6), 0, 0)
            })
            deviceListContainer.addView(emptyCard)
            return
        }

        val groupCard = ParentUi.groupedContainer(this, p)
        for ((idx, dev) in devices.withIndex()) {
            if (idx > 0) groupCard.addView(ParentUi.hairline(this, p, insetStartDp = 38))
            groupCard.addView(buildDeviceRow(dev))
        }
        deviceListContainer.addView(groupCard)
    }

    private fun buildDeviceRow(dev: DeviceStore.SavedDevice): View {
        val isOnline = dev.id in onlineIds
        val hasSession = DeviceStore.hasSessionToken(this, dev.id)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val ph = ParentUi.dp(this@ParentHomeActivity, 16)
            val pv = ParentUi.dp(this@ParentHomeActivity, 14)
            setPadding(ph, pv, ParentUi.dp(this@ParentHomeActivity, 8), pv)
            background = ParentUi.roundedBg(this@ParentHomeActivity, android.graphics.Color.TRANSPARENT, radiusDp = 12, clickable = true)
            isClickable = true
            isFocusable = true
            setOnClickListener { openDeviceConsole(dev) }
        }

        // 左侧 8dp 语义状态圆点：绿=在线，浅灰=离线，省去重复文字胶囊
        val dotColor = if (isOnline) p.green else android.graphics.Color.argb(95, 140, 140, 148)
        row.addView(ParentUi.statusDot(this, dotColor, sizeDp = 8))
        row.addView(ParentUi.spacer(this, 1, 14))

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
        if (dev.pinned) {
            nameLine.addView(ParentUi.spacer(this, 1, 8))
            nameLine.addView(ParentUi.badge(this, "置顶", p.amberSoft, p.amber))
        }
        if (hasSession) {
            nameLine.addView(ParentUi.spacer(this, 1, 6))
            nameLine.addView(ParentUi.badge(this, "已登录", p.surfaceAlt, p.textSecondary))
        }
        titleWrap.addView(nameLine)

        val metaParts = ArrayList<String>()
        metaParts.add(if (dev.isTv) "电视" else "平板/手机")
        metaParts.add(dev.host)
        if (dev.version.isNotBlank()) metaParts.add("v${dev.version}")
        if (dev.questions > 0) metaParts.add("${dev.questions} 题")
        titleWrap.addView(TextView(this).apply {
            text = metaParts.joinToString(" · ")
            textSize = 12.5f
            setTextColor(p.textMuted)
            setPadding(0, ParentUi.dp(this@ParentHomeActivity, 3), 0, 0)
        })
        row.addView(titleWrap)

        val moreBtn = TextView(this).apply {
            text = "⋯"
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(p.textMuted)
            val ph = ParentUi.dp(this@ParentHomeActivity, 10)
            val pv = ParentUi.dp(this@ParentHomeActivity, 6)
            setPadding(ph, pv, ph, pv)
            isClickable = true
            isFocusable = true
            setOnClickListener { v -> showDeviceMenu(v, dev) }
        }
        row.addView(moreBtn)

        row.addView(TextView(this).apply {
            text = "›"
            textSize = 20f
            setTextColor(p.textMuted)
            setPadding(0, 0, ParentUi.dp(this@ParentHomeActivity, 8), 0)
        })

        return row
    }

    private fun showDeviceMenu(anchor: View, dev: DeviceStore.SavedDevice) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 6, 0, "修复权限")
        menu.menu.add(0, 7, 1, "复制管理网址")
        menu.menu.add(0, 1, 2, if (dev.pinned) "取消置顶" else "置顶")
        menu.menu.add(0, 2, 3, "刷新状态")
        menu.menu.add(0, 3, 4, "重装 / 升级")
        if (DeviceStore.hasSessionToken(this, dev.id)) menu.menu.add(0, 5, 5, "退出登录")
        menu.menu.add(0, 4, 6, "移除")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                6 -> openAdbWizard(prefillIp = dev.ip, fixOnly = true)
                7 -> ParentUi.copyToClipboard(this, "StudyOnTV Admin URL", dev.adminUrl, "已复制 ${dev.adminUrl}")
                1 -> {
                    devices = DeviceStore.togglePin(this, dev.id)
                    renderDevices()
                }
                2 -> probeSingleHost(dev.baseUrl, openOnSuccess = false)
                3 -> openAdbWizard(prefillIp = dev.ip, fixOnly = false)
                5 -> {
                    DeviceStore.saveSessionToken(this, dev.id, "")
                    renderDevices()
                    Toast.makeText(this, "已退出登录", Toast.LENGTH_SHORT).show()
                }
                4 -> {
                    devices = DeviceStore.remove(this, dev.id)
                    renderDevices()
                }
            }
            true
        }
        menu.show()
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
