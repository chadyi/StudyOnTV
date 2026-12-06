package com.studyontv.tv

import android.content.Context
import org.json.JSONObject

/**
 * 在线安装状态的落盘与重启对账（#220）。
 *
 * 小米等电视在把安装包交给系统安装器后，会在几十毫秒内停掉本应用；如果状态只放在内存里，
 * 进程重启后面板就会看到 `installState=idle`，误以为从未安装过。这里只持久化
 * `installing` / `error` 两种需要跨进程恢复的状态，下载进度不写盘。
 *
 * 关键区别：`installing` 期间的进程重启是这类 ROM 的正常交接流程，不代表安装失败。
 * 只有确认页超时、且系统里没有活跃会话时，才把状态转成可重试的 `error`。
 */
internal object InstallStateStore {
    @Volatile private var appContextRef: Context? = null

    /** 由 DeviceRuntime / UpdateActivity 在进程启动时注入 applicationContext。 */
    fun attach(ctx: Context) {
        appContextRef = ctx.applicationContext ?: ctx
    }

    private fun toJson(snap: Updater.InstallSnapshot): String = JSONObject()
        .put("state", snap.state)
        .put("progress", snap.progress)
        .put("message", snap.message)
        .put("version", snap.version)
        .put("updatedAtMs", snap.updatedAtMs)
        .put("waitingUser", snap.waitingUser)
        .toString()

    private fun parse(raw: String): Updater.InstallSnapshot? = try {
        val o = JSONObject(raw)
        val state = o.optString("state", "").trim()
        if (state.isEmpty()) null else Updater.InstallSnapshot(
            state = state,
            progress = o.optInt("progress", 0).coerceIn(0, 100),
            message = o.optString("message", ""),
            version = o.optString("version", ""),
            updatedAtMs = o.optLong("updatedAtMs", 0L),
            waitingUser = o.optBoolean("waitingUser", false)
        )
    } catch (_: Exception) {
        null
    }

    fun load(ctx: Context): Updater.InstallSnapshot? = parse(Prefs.installSnapshot(ctx))

    /** 只持久化交接态/失败态；其它状态不写盘，避免下载进度每秒刷盘。 */
    fun persist(snap: Updater.InstallSnapshot) {
        val ctx = appContextRef ?: return
        when (snap.state) {
            "installing", "error" -> Prefs.setInstallSnapshot(ctx, toJson(snap))
            "idle" -> Prefs.setInstallSnapshot(ctx, "")
            else -> Unit
        }
    }

    fun clear() {
        appContextRef?.let {
            Prefs.setInstallSnapshot(it, "")
            Prefs.setInstallSessionId(it, -1)
        }
    }

    /** 安装结果已经返回（成功/失败）后，这次会话就不再需要被重启对账逻辑跟踪。 */
    fun clearSessionId() {
        appContextRef?.let { Prefs.setInstallSessionId(it, -1) }
    }

    /**
     * 进程重启后把落盘的安装快照和当前版本对账：
     * - 目标版本已经装上（当前版本 >= 目标）→ 返回 null，调用方清掉状态和就绪包；
     * - 目标仍比当前新，但确认页还在等用户或刚交接完 → 保持「等待确认」，不要误报失败；
     * - 确认页等待超时且系统里已没有活跃会话 → 转成可见的 error，让面板继续提示并可重试；
     * - 非安装态的快照 → 返回 null，直接丢弃。
     */
    fun reconcile(
        saved: Updater.InstallSnapshot,
        currentVersion: String,
        nowMs: Long,
        hasPendingSession: Boolean = false
    ): Updater.InstallSnapshot? {
        if (saved.state != "installing" && saved.state != "error") return null
        if (saved.version.isNotBlank() && !Updater.isNewer(saved.version, currentVersion)) return null
        if (saved.state == "error") return saved

        val ageMs = if (saved.updatedAtMs > 0L) nowMs - saved.updatedAtMs else Long.MAX_VALUE
        val handoffPending = saved.waitingUser || hasPendingSession
        // 系统里还有会话，或确认页还没超时：继续显示「等待确认」，并把确认页重新拉起来。
        if (handoffPending && ageMs < Updater.CONFIRM_TTL_MS) {
            return saved.copy(
                state = "installing",
                progress = 100,
                message = "安装包已就绪，请在电视上点「继续更新」确认安装",
                waitingUser = true
            )
        }
        // 刚 commit 就被 ROM 杀掉时，长版本回调可能还没触发；给一小段宽限，避免把正常安装误报成失败。
        if (!handoffPending && ageMs < Updater.HANDOFF_RESTORE_GRACE_MS) {
            return saved.copy(
                state = "installing",
                progress = 100,
                message = "安装包已就绪，请在电视上点「继续更新」确认安装",
                waitingUser = true
            )
        }

        val target = saved.version.trim()
        val message = if (target.isEmpty()) {
            "上次安装未完成：电视在安装过程中重启了。请在电视上确认安装，或点「重试更新」。"
        } else {
            "上次安装未完成：电视在安装 v$target 时重启，未检测到新版本。请在电视上确认安装，或点「重试更新」。"
        }
        return Updater.InstallSnapshot(
            state = "error",
            progress = 100,
            message = message,
            version = saved.version,
            updatedAtMs = nowMs
        )
    }
}
