package com.studyontv.runtime

import com.studyontv.host.HostBridge
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 托管于 `:runtime` 的法定节假日自动同步器：
 * - 非 EU 本地隐私版在启动、跨日或开启「周末与节假日上限」时检查宿主 `/api/holidays` 缓存；
 * - 若缓存为空或年份落后于当前年份，后台静默触发 `POST /api/holidays/sync` 并刷新门禁额度，
 *   避免默认「全天可用」或跨年后因未手动点同步导致元旦/春节等法定假日按工作日限额计算。
 */
object RuntimeHolidaySync {
    private const val MIN_VALID_YEAR = 2025
    private const val INITIAL_DELAY_MS = 5_000L
    private val RETRY_DELAYS_MS = longArrayOf(25_000L, 90_000L, 300_000L)

    private val lock = Any()
    private val generation = AtomicLong(0L)
    @Volatile private var bridge: HostBridge? = null
    @Volatile private var syncedYear: Int = 0
    @Volatile private var inFlight: Boolean = false
    private var scheduler: ScheduledExecutorService? = null
    private var pendingTask: ScheduledFuture<*>? = null

    fun start(hostBridge: HostBridge) {
        synchronized(lock) {
            bridge = hostBridge
            syncedYear = 0
            inFlight = false
            generation.incrementAndGet()
            pendingTask?.cancel(false)
            pendingTask = null
            if (hostBridge.env.localOnly) return
            ensureSchedulerLocked()
            scheduleLocked(generation.get(), INITIAL_DELAY_MS, targetYearHint = 0, retryIdx = 0)
        }
    }

    fun stop() {
        synchronized(lock) {
            generation.incrementAndGet()
            pendingTask?.cancel(false)
            pendingTask = null
            inFlight = false
            bridge = null
            try { scheduler?.shutdownNow() } catch (_: Exception) { }
            scheduler = null
        }
    }

    fun onDayChanged(hostBridge: HostBridge?, dayStartMs: Long) {
        val b = hostBridge ?: return
        if (b.env.localOnly) return
        val hintYear = if (dayStartMs > 0L) yearFromEpochMs(dayStartMs) else 0
        synchronized(lock) {
            if (bridge !== b) return
            if (hintYear >= MIN_VALID_YEAR && syncedYear == hintYear) return
            ensureSchedulerLocked()
            scheduleLocked(generation.get(), delayMs = 2_000L, targetYearHint = hintYear, retryIdx = 0)
        }
    }

    fun onConfigSaved(hostBridge: HostBridge?, configJson: String) {
        val b = hostBridge ?: return
        if (b.env.localOnly) return
        val cfg = try { JSONObject(configJson) } catch (_: Exception) { return }
        val usesHoliday = cfg.optBoolean("weekendDailyEnabled", false) ||
            (!cfg.optBoolean("allDay", true) && cfg.optString("holidayMode", "sunday") == "sunday")
        if (!usesHoliday) return
        val curYear = currentYearOrZero()
        synchronized(lock) {
            if (bridge !== b) return
            if (curYear >= MIN_VALID_YEAR && syncedYear == curYear) return
            ensureSchedulerLocked()
            // 不把未校时本地年份硬传作 targetYearHint，交由宿主用网络校时 DeviceClock 判定当年
            scheduleLocked(generation.get(), delayMs = 1_000L, targetYearHint = 0, retryIdx = 0)
        }
    }

    fun needsSync(infoJson: String, targetYear: Int): Boolean {
        val info = try { JSONObject(infoJson) } catch (_: Exception) { return true }
        val cachedYear = info.optInt("year", 0)
        val count = info.optInt("count", 0)
        if (count <= 0 || cachedYear < MIN_VALID_YEAR) return true
        // 系统墙钟停在 1970 年时（targetYear < MIN_VALID_YEAR）不可凭旧年份缓存跳过同步，需交给宿主用网络校时 DeviceClock 判定当年
        if (targetYear < MIN_VALID_YEAR) return true
        if (cachedYear < targetYear) return true
        return false
    }

    fun runSyncOnce(hostBridge: HostBridge, targetYearHint: Int = 0): Boolean {
        if (hostBridge.env.localOnly) return true
        val targetYear = if (targetYearHint >= MIN_VALID_YEAR) targetYearHint else currentYearOrZero()
        val getRaw = try {
            hostBridge.localApi("GET", "/api/holidays", "", asParent = true)
        } catch (_: Throwable) {
            return false
        }
        val getWrap = try { JSONObject(getRaw) } catch (_: Exception) { return false }
        if (getWrap.optInt("status", 0) !in 200..299) return false
        val infoBody = getWrap.optString("body")
        if (!needsSync(infoBody, targetYear)) {
            val cachedYear = try { JSONObject(infoBody).optInt("year", 0) } catch (_: Exception) { 0 }
            if (cachedYear >= MIN_VALID_YEAR) syncedYear = cachedYear
            return true
        }

        // 不带 ?year= 让宿主使用经过网络校时的 DeviceClock.calendar(store) 决定当前年份，避免电视 RTC 掉电停在 1970 年
        val syncPath = if (targetYearHint >= MIN_VALID_YEAR) "/api/holidays/sync?year=$targetYearHint" else "/api/holidays/sync"
        val postRaw = try {
            hostBridge.localApi("POST", syncPath, "{}", asParent = true)
        } catch (_: Throwable) {
            return false
        }
        val postWrap = try { JSONObject(postRaw) } catch (_: Exception) { return false }
        if (postWrap.optInt("status", 0) !in 200..299) return false
        val syncBody = try { JSONObject(postWrap.optString("body")) } catch (_: Exception) { return false }
        if (syncBody.optString("error").isNotEmpty()) return false
        val fetchedYear = syncBody.optInt("year", 0)
        val fetchedCount = syncBody.optInt("count", 0)
        if (fetchedYear < MIN_VALID_YEAR || fetchedCount <= 0) return false
        syncedYear = fetchedYear
        hostBridge.log("info", "HolidaySync", "auto-synced year=$fetchedYear count=$fetchedCount source=${syncBody.optString("source")}")
        try { hostBridge.refreshGateNow() } catch (_: Throwable) { }
        return true
    }

    private fun ensureSchedulerLocked() {
        if (scheduler == null || scheduler?.isShutdown == true) {
            scheduler = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "sotv-holiday-sync").apply { isDaemon = true }
            }
        }
    }

    private fun scheduleLocked(gen: Long, delayMs: Long, targetYearHint: Int, retryIdx: Int) {
        val sched = scheduler ?: return
        if (sched.isShutdown) return
        pendingTask?.cancel(false)
        pendingTask = try {
            sched.schedule({
                executeTask(gen, targetYearHint, retryIdx)
            }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            null
        }
    }

    private fun executeTask(gen: Long, targetYearHint: Int, retryIdx: Int) {
        val hostBridge: HostBridge
        synchronized(lock) {
            if (generation.get() != gen || inFlight) return
            hostBridge = bridge ?: return
            if (hostBridge.env.localOnly) return
            inFlight = true
        }
        val ok = try {
            runSyncOnce(hostBridge, targetYearHint)
        } catch (_: Throwable) {
            false
        }
        synchronized(lock) {
            inFlight = false
            if (!ok && generation.get() == gen && bridge === hostBridge && retryIdx < RETRY_DELAYS_MS.size) {
                scheduleLocked(gen, RETRY_DELAYS_MS[retryIdx], targetYearHint, retryIdx + 1)
            }
        }
    }

    private fun currentYearOrZero(): Int {
        val y = Calendar.getInstance().get(Calendar.YEAR)
        return if (y >= MIN_VALID_YEAR) y else 0
    }

    private fun yearFromEpochMs(ms: Long): Int {
        // dayStartMs 按孩子时区 00:00 计算，加 12 小时避免跨时区元旦零点被设备默认时区前移一天落回上一年
        val cal = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = ms + 12L * 3_600_000L }
        val y = cal.get(Calendar.YEAR)
        return if (y >= MIN_VALID_YEAR) y else 0
    }

    fun resetForTest() {
        stop()
        syncedYear = 0
    }
}
