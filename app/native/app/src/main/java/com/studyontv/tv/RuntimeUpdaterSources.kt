package com.studyontv.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 热更内核双源探测与下载器：
 * 并发查询蒲公英与 GitHub/镜像双源并合并下载候选，保证国内外网络均可拉取并校验 SHA-256。
 */
internal object RuntimeUpdaterSources {
    private const val RUNTIME_JSON_RAW = "https://raw.githubusercontent.com/${Updater.OWNER_REPO}/main/runtime.json"
    private const val RUNTIME_JSON_JSDELIVR = "https://cdn.jsdelivr.net/gh/${Updater.OWNER_REPO}@main/runtime.json"
    private const val GITHUB_RELEASES_LIST = "https://api.github.com/repos/${Updater.OWNER_REPO}/releases?per_page=10"

    fun checkDualSource(
        appCtx: Context,
        currentVer: String,
        currentCode: Int,
        hostApi: Int
    ): Pair<RuntimeVerify.RuntimeRelease?, JSONArray> {
        val log = JSONArray()
        val pgyerLogs = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
        val githubLogs = ArrayList<JSONObject>()
        var pgyerRelease: RuntimeVerify.RuntimeRelease? = null
        val initialPgyerKey = Pgyer.runtimeAppKey(appCtx)

        fun probePgyer(key: String): RuntimeVerify.RuntimeRelease? {
            if (key.isEmpty()) return null
            for ((label, host) in listOf("蒲公英内核" to Pgyer.PRIMARY_HOST, "蒲公英内核备用" to Pgyer.FALLBACK_HOST)) {
                val t0 = System.currentTimeMillis()
                try {
                    val info = Pgyer.runtimeInfo(key, currentVer, currentCode, host)
                    pgyerLogs.add(
                        JSONObject().put("source", label).put("ok", true).put("ms", System.currentTimeMillis() - t0)
                            .put("message", if (info == null) "当前已是最新内核" else "v${info.version} (#${info.code})")
                    )
                    return info
                } catch (e: Exception) {
                    pgyerLogs.add(
                        JSONObject().put("source", label).put("ok", false).put("ms", System.currentTimeMillis() - t0)
                            .put("message", (e.message ?: e.javaClass.simpleName).take(120))
                    )
                }
            }
            return null
        }

        val pgyerThread = if (initialPgyerKey.isNotEmpty()) {
            Thread { pgyerRelease = probePgyer(initialPgyerKey) }.apply { isDaemon = true; start() }
        } else null

        var githubRelease: RuntimeVerify.RuntimeRelease? = null
        val mirrors = Updater.mirrors(appCtx)
        val githubUrls = ArrayList<Pair<String, String>>()
        mirrors.forEach { m ->
            val u = Updater.applyMirror(m, RUNTIME_JSON_RAW)
            if (u.isNotEmpty()) githubUrls.add("镜像清单" to u)
        }
        githubUrls.add("jsDelivr 清单" to RUNTIME_JSON_JSDELIVR)
        githubUrls.add("GitHub 清单" to RUNTIME_JSON_RAW)
        for ((label, url) in githubUrls) {
            val t0 = System.currentTimeMillis()
            try {
                val body = RuntimeVerify.httpGet(url)
                val parsed = RuntimeVerify.parseRuntimeManifestJson(body, label)
                if (parsed != null) {
                    if (parsed.pgyerAppKey.isNotEmpty()) Prefs.setRuntimePgyerAppKey(appCtx, parsed.pgyerAppKey)
                    githubRelease = parsed
                    githubLogs.add(
                        JSONObject().put("source", label).put("ok", true).put("ms", System.currentTimeMillis() - t0)
                            .put("message", "v${parsed.version} (#${parsed.code})")
                    )
                    break
                }
            } catch (e: Exception) {
                githubLogs.add(
                    JSONObject().put("source", label).put("ok", false).put("ms", System.currentTimeMillis() - t0)
                        .put("message", (e.message ?: e.javaClass.simpleName).take(120))
                )
            }
        }
        if (githubRelease == null) {
            val t0 = System.currentTimeMillis()
            try {
                val body = RuntimeVerify.httpGet(GITHUB_RELEASES_LIST)
                val parsed = RuntimeVerify.parseGitHubRuntimeReleasesJson(body, hostApi)
                githubRelease = parsed
                githubLogs.add(
                    JSONObject().put("source", "GitHub Release").put("ok", true).put("ms", System.currentTimeMillis() - t0)
                        .put("message", if (parsed == null) "当前已是最新内核" else "v${parsed.version} (#${parsed.code})")
                )
            } catch (e: Exception) {
                githubLogs.add(
                    JSONObject().put("source", "GitHub Release").put("ok", false).put("ms", System.currentTimeMillis() - t0)
                        .put("message", (e.message ?: e.javaClass.simpleName).take(120))
                )
            }
        }

        if (pgyerThread != null) {
            try { pgyerThread.join(18_000L) } catch (_: InterruptedException) { }
        } else {
            val discoveredKey = Pgyer.runtimeAppKey(appCtx)
            if (discoveredKey.isNotEmpty()) pgyerRelease = probePgyer(discoveredKey)
        }
        pgyerLogs.forEach { log.put(it) }
        githubLogs.forEach { log.put(it) }

        val merged = RuntimeVerify.mergeDualSourceReleases(pgyerRelease, githubRelease, hostApi, currentCode, mirrors)
        return merged to log
    }

    fun downloadRuntimeApk(
        release: RuntimeVerify.RuntimeRelease,
        dest: File,
        onError: (String) -> Unit
    ): String? {
        for ((label, candidateUrl) in release.downloadUrls) {
            try {
                RuntimeVerify.downloadApk(candidateUrl, dest)
                if (release.sha256.isNotEmpty() && !RuntimeVerify.sha256File(dest).equals(release.sha256, ignoreCase = true)) {
                    onError("$label 校验和不一致")
                    dest.delete()
                    continue
                }
                return label
            } catch (e: Exception) {
                onError("$label 下载失败：${(e.message ?: e.javaClass.simpleName).take(80)}")
                dest.delete()
            }
        }
        return null
    }
}
