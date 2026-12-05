package com.studyontv.tv

import android.content.Context

object DeviceRuntime {
    private var server: LanServer? = null
    lateinit var store: LocalStore
        private set
    lateinit var appContext: Context
        private set
    lateinit var learning: LearningEngine
        private set

    @Synchronized
    fun ensure(context: Context) {
        if (server != null) return
        val app = context.applicationContext
        appContext = app
        Diag.installCrashHandler()
        CrashDetector.install(app)   // 在 Diag handler 之后安装，确保我们的 handler 在最外层
        // 若用户已同意 & 配置了 endpoint，则上传上次崩溃日志到自建 Worker
        Diag.uploadPendingCrash(
            context = app,
            endpoint = Prefs.crashEndpoint(app),
            token = Prefs.crashToken(app)
        )
        Diag.info("App", "start version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) sdk=${android.os.Build.VERSION.SDK_INT} model=${android.os.Build.MODEL}")
        // 要在 GateService.onCreate 之前读：用未清除的「服务在跑」标记判断上一个进程是不是被系统清理（#120）
        ProcessHealth.noteProcessStart(app)
        (app as android.app.Application).registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) {
                Foreground.resumeOwn(activity)
                GateService.onOwnActivityResumed()
            }
            override fun onActivityPaused(activity: android.app.Activity) { Foreground.pauseOwn(activity) }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
        store = LocalStore(app)
        SeedAssets.ensureQuestions(app, store)
        // 同步框架自愈：注册复活账户（幂等），持有 WRITE_SECURE_SETTINGS 时顺带修复无障碍
        GuardSync.ensure(app)
        GuardSync.heal(app)
        learning = LearningEngine(store)
        LearningNavigation.start(learning)
        // 上次在线安装交接后本进程可能被系统直接杀掉：启动时先恢复安装状态，再开放 HTTP 接口，
        // 避免家长面板在重启窗口里看到 installState 回到 idle。
        UpdateDownload.attach(app)
        UpdateDownload.restoreInstallState(app)
        server = LanServer(app, store, app.assets).also {
            it.start()
            Prefs.setLocalPort(app, it.boundPort)
        }
        WebShell.PrefsHolder.baseUrl = Prefs.localBase(app)
        if (GradingService.settings(store).optString("mode") == "ai") {
            val pending = store.reviews("pending")
            for (i in 0 until pending.length()) GradingService.enqueue(store, learning, pending.getJSONObject(i).getString("id"))
        }
        // 体验提升计划：按间隔自动在后台上报运行诊断日志
        Diag.uploadRuntimeLogsIfDue(app)
        // 后台静默检查更新并预下载安装包（EU Local-Only 内部直接跳过）
        Updater.check(app) { }
    }

    fun connection(context: Context): org.json.JSONObject {
        ensure(context)
        return org.json.JSONObject().put("ip", server?.localIp() ?: "")
            .put("port", Prefs.localPort(context)).put("token", store.adminToken())
    }
}
