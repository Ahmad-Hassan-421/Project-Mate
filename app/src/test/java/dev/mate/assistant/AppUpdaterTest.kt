package dev.mate.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun parseLatestReleaseReturnsUpdateOnlyWhenRemoteVersionCodeIsNewer() {
        val json = """
            {
              "tag_name": "v2.1.45",
              "draft": false,
              "body": "Automated GitHub Actions build\nversionCode=145\nIncludes Cloud Hub and In-App Updater.",
              "assets": [
                {
                  "name": "MateAgent-v2.1.45.apk",
                  "browser_download_url": "https://github.com/Ahmad-Hassan-421/Project-Mate/releases/download/v2.1.45/MateAgent-v2.1.45.apk"
                }
              ]
            }
        """.trimIndent()

        val newer = AppUpdater.parseLatestRelease(json, currentVersionCode = 32)
        assertNotNull(newer)
        assertEquals(145L, newer!!.versionCode)
        assertEquals("2.1.45", newer.versionName)
        assertEquals("MateAgent-v2.1.45.apk", newer.assetName)

        // Already up to date
        val same = AppUpdater.parseLatestRelease(json, currentVersionCode = 145)
        assertNull(same)
    }

    @Test
    fun untrustedDownloadHostOrHttpIsRejected() {
        val badJson = """
            {
              "tag_name": "v9.9.9",
              "draft": false,
              "body": "versionCode=999",
              "assets": [
                {
                  "name": "evil.apk",
                  "browser_download_url": "https://evil.example.com/mate.apk"
                }
              ]
            }
        """.trimIndent()
        assertNull(AppUpdater.parseLatestRelease(badJson, currentVersionCode = 1))
        assertTrue(AppUpdater.isTrustedDownloadHost("objects.githubusercontent.com"))
        assertTrue(AppUpdater.isTrustedDownloadHost("github.com"))
        assertFalse(AppUpdater.isTrustedDownloadHost("evil.com"))
    }
}
