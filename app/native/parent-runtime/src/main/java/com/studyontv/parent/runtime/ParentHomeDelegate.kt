package com.studyontv.parent.runtime

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.studyontv.parent.host.ParentActivityDelegate
import com.studyontv.parent.host.ParentOsKernel
import org.json.JSONArray
import org.json.JSONObject

/**
 * 隔离持有 `ParentOsKernel` 的挂点：仅在 `parentHostApi >= 2` 底座调用 `onKernelAttach` 时才触发类加载，
 * 避免 `parentHostApi = 1` 旧底座加载 `ParentRuntimeEntryImpl` 时引用缺失的 API 2 类型。
 */
internal object ParentOsKernelHost {
    @Volatile private var kernelRef: ParentOsKernel? = null

    fun attach(kernel: ParentOsKernel) {
        kernelRef = kernel
    }

    fun detach() {
        kernelRef = null
    }

    fun createActivityDelegate(
        slot: String,
        activity: Activity,
        runtimeVersion: String,
        manifestUrls: List<String>,
        consoleBridgeHandler: (String, String, String) -> String?
    ): ParentActivityDelegate? {
        val k = kernelRef ?: return null
        return when (slot) {
            "home" -> ParentHomeDelegate(activity, k, runtimeVersion, manifestUrls)
            "console" -> ParentConsoleDelegate(activity, k, consoleBridgeHandler)
            "proxy:runtime_info" -> ParentRuntimeInfoDelegate(activity, k)
            else -> null
        }
    }
}

/** 家长端首页与通用占位 Activity 槽位委托：均运行在 `:parent-runtime`，可独立热更。 */
class ParentHomeDelegate(
    private val activity: Activity,
    private val kernel: ParentOsKernel,
    private val runtimeVersion: String,
    private val manifestUrls: List<String>
) : ParentActivityDelegate {
    override fun onCreate(savedInstanceState: Bundle?) {
        val root = ParentHomeRuntimeView.build(activity, kernel.bridge, runtimeVersion, manifestUrls)
        activity.setContentView(root)
    }
}

class ParentRuntimeInfoDelegate(
    private val activity: Activity,
    private val kernel: ParentOsKernel
) : ParentActivityDelegate {
    override fun onCreate(savedInstanceState: Bundle?) {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val info = JSONObject()
            .put("runtimeVersion", BuildConfig.PARENT_RUNTIME_VERSION)
            .put("runtimeCode", BuildConfig.PARENT_RUNTIME_CODE)
            .put("hostApi", BuildConfig.PARENT_HOST_API_VERSION)
            .put("localOnly", kernel.env.localOnly)
            .put("fileProviderAuthority", kernel.fileProviderAuthority())
            .put("capabilities", JSONArray(kernel.bootloader.capabilities().sorted()))
            .put("bootloader", try { JSONObject(kernel.bootloader.statusJson()) } catch (_: Throwable) { JSONObject() })

        val root = ScrollView(activity).apply { setBackgroundColor(Color.parseColor("#0F1218")) }
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        col.addView(TextView(activity).apply {
            text = "家长端软件内核信息"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            paint.isFakeBoldText = true
        })
        col.addView(TextView(activity).apply {
            text = info.toString(2)
            setTextColor(Color.parseColor("#C7D2E2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(12), 0, dp(16))
        })
        col.addView(Button(activity).apply {
            text = "关闭"
            setOnClickListener { activity.finish() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.END
        })
        root.addView(col)
        activity.setContentView(root)
    }
}
