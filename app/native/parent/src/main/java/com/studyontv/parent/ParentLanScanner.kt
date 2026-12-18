package com.studyontv.parent

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 家长端多通道局域网设备扫描器：
 * 并行运行 UDP 18099 广播、mDNS（`_studyontv._tcp.`）浏览与已存设备并发直连探测，
 * 每发现一台设备立即流式回调，避免干等整轮扫描超时。
 */
object ParentLanScanner {
    data class ScanResult(
        val merged: List<DeviceStore.SavedDevice>,
        val liveIds: Set<String>,
        val udpCount: Int,
        val mdnsCount: Int,
        val subnetCount: Int = 0
    )

    internal fun computeScanPoolSize(probeTargetCount: Int): Int =
        (2 + probeTargetCount.coerceAtLeast(0)).coerceIn(4, 12)

    internal fun shouldRunSubnetFallback(savedIds: Set<String>, liveIds: Set<String>): Boolean =
        liveIds.isEmpty() || (savedIds.isNotEmpty() && !liveIds.containsAll(savedIds))

    fun scan(
        context: Context,
        onStreamUpdate: (merged: List<DeviceStore.SavedDevice>, liveIds: Set<String>) -> Unit
    ): ScanResult {
        val foundLock = Any()
        val foundMap = LinkedHashMap<String, LanNet.DiscoveredDevice>()
        val savedSnapshot = DeviceStore.load(context)
        val probeTargets = savedSnapshot.take(10)
        // 按目标数动态开并发，避免多台离线设备占满固定 4 线程池阻塞 UDP/mDNS 与在线设备探测
        val scanPool = Executors.newFixedThreadPool(computeScanPoolSize(probeTargets.size))

        fun onDeviceStreamed(dev: LanNet.DiscoveredDevice) {
            val liveSnapshot: List<LanNet.DiscoveredDevice>
            val liveIds: Set<String>
            synchronized(foundLock) {
                val prev = foundMap.put(dev.id, dev)
                if (prev != null && prev.ip == dev.ip && prev.port == dev.port && prev.name == dev.name) return
                liveSnapshot = foundMap.values.toList()
                liveIds = foundMap.keys.toSet()
            }
            val merged = DeviceStore.recordDiscovered(context, liveSnapshot)
            onStreamUpdate(merged, liveIds)
        }

        var udpCount = 0
        var mdnsCount = 0
        var subnetCount = 0
        try {
            val latch = CountDownLatch(2 + probeTargets.size)
            scanPool.execute {
                try {
                    udpCount = LanNet.discoverStudyOnTvDevices(timeoutMs = 1200L, onFound = ::onDeviceStreamed).size
                } finally {
                    latch.countDown()
                }
            }
            scanPool.execute {
                try {
                    mdnsCount = ParentMdnsDiscovery.browse(context, timeoutMs = 1200L, onFound = ::onDeviceStreamed).size
                } finally {
                    latch.countDown()
                }
            }
            for (saved in probeTargets) {
                scanPool.execute {
                    try {
                        val alreadyFound = synchronized(foundLock) { saved.id in foundMap }
                        if (!alreadyFound) {
                            LanNet.probeHello(saved.ip, saved.port, timeoutMs = 1200, scheme = saved.scheme)
                                ?.let(::onDeviceStreamed)
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await(2000L, TimeUnit.MILLISECONDS)
        } finally {
            scanPool.shutdownNow()
        }

        val (liveAfterPrimary, foundIps) = synchronized(foundLock) {
            foundMap.keys.toSet() to foundMap.values.map { it.ip }.toSet()
        }
        val savedLanIds = savedSnapshot.filter { LanNet.isPrivateLanIp(it.ip) }.map { it.id }.toSet()
        if (shouldRunSubnetFallback(savedLanIds, liveAfterPrimary)) {
            subnetCount = LanNet.scanStudyOnTvSubnet(
                port = LanNet.DEFAULT_HTTP_PORT,
                connectTimeoutMs = 220,
                maxTotalMs = 1200L,
                skipIps = foundIps,
                onFound = ::onDeviceStreamed
            ).size
        }

        val finalFound = synchronized(foundLock) { foundMap.values.toList() }
        val merged = if (finalFound.isNotEmpty()) {
            DeviceStore.recordDiscovered(context, finalFound)
        } else {
            savedSnapshot
        }
        return ScanResult(
            merged = merged,
            liveIds = finalFound.map { it.id }.toSet(),
            udpCount = udpCount,
            mdnsCount = mdnsCount,
            subnetCount = subnetCount
        )
    }
}
