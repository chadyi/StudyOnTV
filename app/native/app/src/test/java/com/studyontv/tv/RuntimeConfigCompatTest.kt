package com.studyontv.tv

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.runtime.RuntimeEntryImpl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeConfigCompatTest {

    private class FakeBridge(
        private val hostSupportsLookFields: Boolean,
        private val hostSupportsRestFields: Boolean = false
    ) : HostBridge {
        override val env = HostEnv("tv", "0.7.4", 83, localOnly = true, debug = false)
        var activeChild = "child-a"
        val kv = mutableMapOf<String, String>()
        var hostConfig = JSONObject().put("theme", "dark").put("version", 1)
        var lastPutBody: String = ""
        val mediaDir: java.io.File = java.nio.file.Files.createTempDirectory("sotv-rt-cfg-test").toFile()

        override fun log(level: String, tag: String, message: String) {}
        override fun configJson(): String = hostConfig.toString()
        override fun isTv(): Boolean = true
        override fun showGate(reason: String): Boolean = false
        override fun hideGates() {}
        override fun refreshGateNow() {}

        override fun saveMedia(dataUrlOrBase64: String, mime: String): String {
            val raw = if (dataUrlOrBase64.startsWith("data:")) dataUrlOrBase64 else "data:$mime;base64,$dataUrlOrBase64"
            return MediaStore.sanitizeDrawingRef(mediaDir, raw)
        }

        override fun kvGet(key: String, childScoped: Boolean): String {
            if (!isValidRuntimeKvKey(key)) return ""
            return kv[if (childScoped) "$activeChild:$key" else key].orEmpty()
        }

        override fun kvSet(key: String, value: String, childScoped: Boolean): Boolean {
            if (!isValidRuntimeKvKey(key)) return false
            kv[if (childScoped) "$activeChild:$key" else key] = value
            return true
        }

        override fun kvRemove(key: String, childScoped: Boolean): Boolean {
            if (!isValidRuntimeKvKey(key)) return false
            kv.remove(if (childScoped) "$activeChild:$key" else key)
            return true
        }

        override fun localApi(
            method: String,
            path: String,
            bodyJson: String,
            asParent: Boolean,
            bypassIntercept: Boolean
        ): String {
            assertTrue(bypassIntercept)
            if (method == "PUT" && path == "/api/config") {
                lastPutBody = bodyJson
                val input = JSONObject(bodyJson)
                hostConfig.put("version", hostConfig.optInt("version", 1) + 1)
                if (hostSupportsLookFields) {
                    if (input.has("learningColor")) hostConfig.put("learningColor", input.getString("learningColor"))
                    if (input.has("learningStyle")) hostConfig.put("learningStyle", input.getString("learningStyle"))
                }
                if (hostSupportsRestFields) {
                    if (input.has("restImageMode")) hostConfig.put("restImageMode", input.getString("restImageMode"))
                    if (input.has("restImage")) hostConfig.put("restImage", input.getString("restImage"))
                }
                return JSONObject()
                    .put("status", 200)
                    .put("body", JSONObject().put("config", JSONObject(hostConfig.toString())).toString())
                    .toString()
            }
            if (method == "GET" && (path.startsWith("/api/state") || path.startsWith("/api/learning/state"))) {
                if (path.startsWith("/api/learning/state")) assertEquals(false, asParent)
                return JSONObject()
                    .put("status", 200)
                    .put("body", JSONObject().put("config", JSONObject(hostConfig.toString())).toString())
                    .toString()
            }
            return JSONObject().put("status", 404).put("body", "{}").toString()
        }
    }

    @Test
    fun persistsAndInjectsLearningColorAndStyleOnLegacyHostPerChild() {
        val bridge = FakeBridge(hostSupportsLookFields = false)
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        // 未保存过外观字段时 GET 走零开销快路径（不拦截）
        assertNull(
            entry.lan.interceptApi(
                RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
            )
        )

        // 非法色值直接 400 拒绝
        val bad = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"learningColor":"rainbow"}""", isParent = true, isDevice = false, isLocal = true)
        )
        assertEquals(400, bad?.statusCode)

        // 老宿主保存 learningColor 与 learningStyle 后，响应与后续轮询状态均正确回填
        val put = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"learningColor":"blue","learningStyle":"cards"}""", isParent = true, isDevice = false, isLocal = true)
        )!!
        assertEquals(200, put.statusCode)
        val putCfg = JSONObject(put.jsonBody).getJSONObject("config")
        assertEquals("blue", putCfg.getString("learningColor"))
        assertEquals("cards", putCfg.getString("learningStyle"))

        val devicePoll = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/learning/state", mapOf("study" to "1"), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        val pollCfg = JSONObject(devicePoll.jsonBody).getJSONObject("config")
        assertEquals("blue", pollCfg.getString("learningColor"))
        assertEquals("cards", pollCfg.getString("learningStyle"))

        // 切到第二个孩子后互相隔离，不串色
        bridge.activeChild = "child-b"
        assertNull(
            entry.lan.interceptApi(
                RuntimeApiRequest("GET", "/api/state", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
            )
        )
    }

    @Test
    fun yieldsToNativeHostAndClearsLegacyKvWhenHostSupportsLookFields() {
        val bridge = FakeBridge(hostSupportsLookFields = true)
        bridge.hostConfig.put("learningColor", "green").put("learningStyle", "lines")
        bridge.kvSet("rt_cfg_learning_color", "violet", childScoped = true)
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        val put = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"learningColor":"honey","learningStyle":"book"}""", isParent = true, isDevice = false, isLocal = true)
        )!!
        assertEquals(200, put.statusCode)
        val cfg = JSONObject(put.jsonBody).getJSONObject("config")
        assertEquals("honey", cfg.getString("learningColor"))
        assertEquals("book", cfg.getString("learningStyle"))
        assertEquals("", bridge.kvGet("rt_cfg_learning_color", childScoped = true))
    }

    @Test
    fun persistsRestImageAsLocalMediaOnLegacyHostAndRejectsExternalOrSvg() {
        val bridge = FakeBridge(hostSupportsLookFields = true, hostSupportsRestFields = false)
        try {
            val entry = RuntimeEntryImpl()
            entry.onStart(bridge)

            // 拒绝非法模式、公网外链与 SVG（保证 EU 零外联与安全边界）
            assertEquals(
                400,
                entry.lan.interceptApi(
                    RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"restImageMode":"video"}""", isParent = true, isDevice = false, isLocal = true)
                )?.statusCode
            )
            assertEquals(
                400,
                entry.lan.interceptApi(
                    RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"restImage":"https://example.com/vista.jpg"}""", isParent = true, isDevice = false, isLocal = true)
                )?.statusCode
            )
            assertEquals(
                400,
                entry.lan.interceptApi(
                    RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"restImage":"data:image/svg+xml;base64,PHN2Zz48L3N2Zz4="}""", isParent = true, isDevice = false, isLocal = true)
                )?.statusCode
            )

            // 上传光栅 Data URL 时先落盘换短路径再转发宿主，不把大图透传给宿主 PUT /api/config
            val pngDataUrl = "data:image/png;base64," + MediaStore.encodeBase64(byteArrayOf(137.toByte(), 80, 78, 71, 1, 2, 3))
            val putBody = JSONObject().put("restImageMode", "custom").put("restImage", pngDataUrl).toString()
            val put = entry.lan.interceptApi(
                RuntimeApiRequest("PUT", "/api/config", emptyMap(), putBody, isParent = true, isDevice = false, isLocal = true)
            )!!
            assertEquals(200, put.statusCode)
            assertTrue(!bridge.lastPutBody.contains("data:image/"))
            val putCfg = JSONObject(put.jsonBody).getJSONObject("config")
            assertEquals("custom", putCfg.getString("restImageMode"))
            val savedPath = putCfg.getString("restImage")
            assertTrue(MediaStore.isRasterMediaPath(savedPath))

            // 设备端轮询状态回填自定义远眺图，第二个孩子严格隔离
            val poll = entry.lan.interceptApi(
                RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
            )!!
            val pollCfg = JSONObject(poll.jsonBody).getJSONObject("config")
            assertEquals("custom", pollCfg.getString("restImageMode"))
            assertEquals(savedPath, pollCfg.getString("restImage"))

            bridge.activeChild = "child-b"
            assertNull(
                entry.lan.interceptApi(
                    RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
                )
            )

            // 切回默认远眺图并清空自定义图后，兼容 KV 自动回收，重新走零开销快路径
            bridge.activeChild = "child-a"
            val reset = entry.lan.interceptApi(
                RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"restImageMode":"vista","restImage":""}""", isParent = true, isDevice = false, isLocal = true)
            )!!
            assertEquals(200, reset.statusCode)
            assertEquals("", bridge.kvGet("rt_cfg_rest_image_mode", childScoped = true))
            assertEquals("", bridge.kvGet("rt_cfg_rest_image", childScoped = true))
            assertNull(
                entry.lan.interceptApi(
                    RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
                )
            )
        } finally {
            bridge.mediaDir.deleteRecursively()
        }
    }

    @Test
    fun yieldsRestImageToNativeHostAndClearsCompatKv() {
        val bridge = FakeBridge(hostSupportsLookFields = true, hostSupportsRestFields = true)
        try {
            bridge.hostConfig.put("restImageMode", "vista").put("restImage", "")
            bridge.kvSet("rt_cfg_rest_image_mode", "none", childScoped = true)
            val entry = RuntimeEntryImpl()
            entry.onStart(bridge)

            val put = entry.lan.interceptApi(
                RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"restImageMode":"none"}""", isParent = true, isDevice = false, isLocal = true)
            )!!
            assertEquals(200, put.statusCode)
            assertEquals("none", JSONObject(put.jsonBody).getJSONObject("config").getString("restImageMode"))
            assertEquals("", bridge.kvGet("rt_cfg_rest_image_mode", childScoped = true))
        } finally {
            bridge.mediaDir.deleteRecursively()
        }
    }
}
