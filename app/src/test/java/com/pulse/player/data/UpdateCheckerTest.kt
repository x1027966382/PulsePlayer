package com.pulse.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test fun parseTagForms() {
        assertEquals("3.18" to 17, UpdateChecker.parseTag("v3.18-build17"))
        assertEquals("3.18" to null, UpdateChecker.parseTag("v3.18"))
        assertEquals("3.18.1" to 3, UpdateChecker.parseTag("3.18.1-build3"))
        assertNull(UpdateChecker.parseTag("latest"))
        assertNull(UpdateChecker.parseTag("v3.18-beta"))
        assertNull(UpdateChecker.parseTag(""))
    }

    @Test fun compareVersionsNumeric() {
        assertTrue(UpdateChecker.compareVersions("3.18", "3.17") > 0)
        assertTrue(UpdateChecker.compareVersions("3.9", "3.18") < 0)
        assertEquals(0, UpdateChecker.compareVersions("3.18", "3.18"))
        assertEquals(0, UpdateChecker.compareVersions("3.18.0", "3.18"))
        assertTrue(UpdateChecker.compareVersions("4.0", "3.99") > 0)
        assertTrue(UpdateChecker.isNewer("3.19", "3.18"))
        assertFalse(UpdateChecker.isNewer("3.18", "3.18"))
        assertFalse(UpdateChecker.isNewer("3.17", "3.18"))
    }

    @Test fun silentCheckDailyThrottle() {
        val day = UpdateChecker.SILENT_INTERVAL_MS
        val now = 1_700_000_000_000L
        assertFalse(UpdateChecker.shouldSilentCheck(false, 0L, now))
        assertTrue(UpdateChecker.shouldSilentCheck(true, 0L, now))
        assertFalse(UpdateChecker.shouldSilentCheck(true, now - day + 1, now))
        assertTrue(UpdateChecker.shouldSilentCheck(true, now - day, now))
        assertTrue(UpdateChecker.shouldSilentCheck(true, now - 7 * day, now))
    }

    @Test fun parseReleaseJsonPicksApkAsset() {
        val json = """
            {
              "tag_name": "v3.19-build18",
              "html_url": "https://github.com/x1027966382/PulsePlayer/releases/tag/v3.19-build18",
              "body": "修复闪退\n新增检查更新 \"引号\" 测试",
              "assets": [
                {"name": "notes.txt",
                 "browser_download_url": "https://github.com/x/y/releases/download/v3.19-build18/notes.txt"},
                {"name": "PulsePlayer-v3.19-build18.apk",
                 "browser_download_url": "https://github.com/x1027966382/PulsePlayer/releases/download/v3.19-build18/PulsePlayer-v3.19-build18.apk"}
              ]
            }
        """.trimIndent()
        val r = UpdateChecker.parseReleaseJson(json)!!
        assertEquals("v3.19-build18", r.tag)
        assertEquals("3.19", r.version)
        assertEquals(18, r.build)
        assertEquals("v3.19-build18", r.displayVersion)
        assertEquals("修复闪退\n新增检查更新 \"引号\" 测试", r.notes)
        assertTrue(r.downloadUrl.endsWith(".apk"))
    }

    @Test fun parseReleaseJsonFallbacks() {
        // 无 APK 资产：下载退回 Release 页面
        val noApk = """{"tag_name":"v3.19","html_url":"https://example.com/r","body":""}"""
        val r = UpdateChecker.parseReleaseJson(noApk)!!
        assertEquals("https://example.com/r", r.downloadUrl)
        assertNull(r.build)
        assertEquals("v3.19", r.displayVersion)
        // 坏响应不崩、返回 null
        assertNull(UpdateChecker.parseReleaseJson("{}"))
        assertNull(UpdateChecker.parseReleaseJson("not json"))
        assertNull(UpdateChecker.parseReleaseJson("""{"tag_name":"nightly"}"""))
    }
}
