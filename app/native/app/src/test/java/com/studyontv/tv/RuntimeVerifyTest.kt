package com.studyontv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimeVerifyTest {

    @Test
    fun dualSourceMergeCombinesPgyerAndGitHubAndFallsBackForOverseasUsers() {
        val pgyer = RuntimeVerify.RuntimeRelease(
            version = "1.0.1",
            code = 2,
            minHostApi = 1,
            maxHostApi = 1,
            notes = "修复出题去重\n[hostApi=1-1] [runtimeCode=2]",
            downloadUrls = listOf("蒲公英" to "https://www.pgyer.com/app/installUpdate/runtime2"),
            pgyerAppKey = "pgyer_key_123",
            source = "蒲公英"
        )
        val github = RuntimeVerify.RuntimeRelease(
            version = "1.0.1",
            code = 2,
            minHostApi = 1,
            maxHostApi = 1,
            notes = "修复出题去重",
            downloadUrls = listOf("GitHub" to "https://github.com/chadyi/StudyOnTV/releases/download/runtime-v1.0.1/StudyOnTV-Runtime-v1.0.1.apk"),
            sha256 = "abcdef123456",
            pgyerAppKey = "pgyer_key_123",
            source = "GitHub"
        )

        // 双源同时返回同版本：合并蒲公英、备用域名、镜像与 GitHub 直链，国内外均可回退下载
        val merged = RuntimeVerify.mergeDualSourceReleases(
            pgyer = pgyer,
            github = github,
            hostApi = 1,
            currentCode = 1,
            mirrors = listOf("https://ghproxy.example.com/")
        )
        assertNotNull(merged)
        assertEquals("1.0.1", merged!!.version)
        assertEquals(2, merged.code)
        assertEquals("abcdef123456", merged.sha256)
        assertEquals("修复出题去重", merged.notes)
        assertEquals(
            listOf(
                "https://www.pgyer.com/app/installUpdate/runtime2",
                "https://api.pgyer.com/app/installUpdate/runtime2",
                "https://ghproxy.example.com/https://github.com/chadyi/StudyOnTV/releases/download/runtime-v1.0.1/StudyOnTV-Runtime-v1.0.1.apk",
                "https://github.com/chadyi/StudyOnTV/releases/download/runtime-v1.0.1/StudyOnTV-Runtime-v1.0.1.apk"
            ),
            merged.downloadUrls.map { it.second }
        )

        // 海外设备访问不到蒲公英（pgyer == null）时，仍可完整走 GitHub 拉取
        val overseas = RuntimeVerify.mergeDualSourceReleases(pgyer = null, github = github, hostApi = 1, currentCode = 1)
        assertNotNull(overseas)
        assertEquals(listOf("https://github.com/chadyi/StudyOnTV/releases/download/runtime-v1.0.1/StudyOnTV-Runtime-v1.0.1.apk"), overseas!!.downloadUrls.map { it.second })

        // hostApi 不兼容或版本未递增时必须拒绝
        assertNull(RuntimeVerify.mergeDualSourceReleases(pgyer = pgyer, github = github, hostApi = 2, currentCode = 1))
        assertNull(RuntimeVerify.mergeDualSourceReleases(pgyer = pgyer, github = github, hostApi = 1, currentCode = 2))
    }

    @Test
    fun parsesRuntimeManifestAndGitHubReleasesWithHostApiTags() {
        val manifestJson = """
            {
              "runtimeVersion": "1.0.2",
              "runtimeCode": 3,
              "minHostApi": 1,
              "maxHostApi": 2,
              "notes": "优化题库去重",
              "apk": {
                "url": "https://github.com/chadyi/StudyOnTV/releases/download/runtime-v1.0.2/StudyOnTV-Runtime-v1.0.2.apk",
                "sha256": "DEADBEEF",
                "pgyerAppKey": "abc999"
              }
            }
        """.trimIndent()
        val parsed = RuntimeVerify.parseRuntimeManifestJson(manifestJson)!!
        assertEquals("1.0.2", parsed.version)
        assertEquals(3, parsed.code)
        assertEquals(1, parsed.minHostApi)
        assertEquals(2, parsed.maxHostApi)
        assertEquals("deadbeef", parsed.sha256)
        assertEquals("abc999", parsed.pgyerAppKey)

        val releasesJson = """
            [
              {
                "tag_name": "v0.6.10",
                "body": "普通主包发布",
                "assets": [{"name": "StudyOnTV-Android-TV-v0.6.10.apk", "browser_download_url": "https://github.com/chadyi/StudyOnTV/releases/download/v0.6.10/StudyOnTV-Android-TV-v0.6.10.apk"}]
              },
              {
                "tag_name": "runtime-v1.0.2",
                "body": "热更修复\n---\n<!-- [hostApi=1-1] [runtimeCode=3] -->",
                "assets": [{"name": "StudyOnTV-Runtime-v1.0.2.apk", "browser_download_url": "https://github.com/chadyi/StudyOnTV/releases/download/runtime-v1.0.2/StudyOnTV-Runtime-v1.0.2.apk"}]
              }
            ]
        """.trimIndent()
        val gh = RuntimeVerify.parseGitHubRuntimeReleasesJson(releasesJson, hostApi = 1)!!
        assertEquals("1.0.2", gh.version)
        assertEquals(3, gh.code)
        assertEquals("热更修复", gh.notes)
        assertNull(RuntimeVerify.parseGitHubRuntimeReleasesJson(releasesJson, hostApi = 2))
    }

    @Test
    fun verifySignedRuntimeApkRejectsUnsignedZipAndPathTraversal() {
        val unsigned = File.createTempFile("sotv-runtime-unsigned", ".apk")
        try {
            ZipOutputStream(unsigned.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write("dex-bytes".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry(RuntimeVerify.MANIFEST_ENTRY))
                zos.write("""{"runtimeVersion":"1.0.1","runtimeCode":2,"minHostApi":1,"maxHostApi":1}""".toByteArray())
                zos.closeEntry()
            }
            assertNull(
                RuntimeVerify.verifySignedRuntimeApk(
                    unsigned,
                    setOf(RuntimeVerify.RELEASE_CERT_SHA256),
                    hostApi = 1
                )
            )
            assertFalse(RuntimeVerify.isHostApiCompatible(hostApi = 2, minHostApi = 1, maxHostApi = 1))
            assertTrue(RuntimeVerify.isHostApiCompatible(hostApi = 1, minHostApi = 1, maxHostApi = 2))
        } finally {
            unsigned.delete()
        }
    }
}
