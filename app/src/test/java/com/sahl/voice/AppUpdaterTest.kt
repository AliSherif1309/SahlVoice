package com.sahl.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test fun comparesVersionComponentsNumerically() {
        assertTrue(isNewerVersion("v1.0.6", "1.0.5"))
        assertTrue(isNewerVersion("v1.0.10", "1.0.9"))
        assertFalse(isNewerVersion("v1.0.5", "1.0.5"))
        assertFalse(isNewerVersion("v0.9.9", "1.0.0"))
        assertFalse(isNewerVersion("latest", "1.0.0"))
    }

    @Test fun comparesPrereleasesAndIgnoresBuildMetadata() {
        assertTrue(isNewerVersion("v1.0.6", "1.0.6-rc.9"))
        assertTrue(isNewerVersion("v1.0.6-rc.10", "1.0.6-rc.9"))
        assertFalse(isNewerVersion("v1.0.6-rc.1", "1.0.6"))
        assertFalse(isNewerVersion("v1.0.6+build.2", "1.0.6+build.1"))
    }

    @Test fun selectsHttpsApkFromReleaseAssets() {
        val apkUrl = "https://github.com/AliSherif1309/SahlVoice/releases/download/v1.0.6/SahlVoice-v1.0.6.apk"
        val release = AppUpdater.parseRelease(
            """{"tag_name":"v1.0.6","assets":[
                {"browser_download_url":"https://github.com/release.zip"},
                {"browser_download_url":"http://github.com/release.apk"},
                {"browser_download_url":"/release.apk"},
                {"browser_download_url":"https:///release.apk"},
                {"browser_download_url":"$apkUrl","size":12345}
            ]}"""
        )
        assertEquals("v1.0.6", release.tag)
        assertEquals(apkUrl, release.apkUrl)
        assertEquals(12345L, release.apkSize)
    }

    @Test fun keepsReleaseVersionWhenNoInstallableAssetExists() {
        val release = AppUpdater.parseRelease(
            """{"tag_name":"v1.0.6","assets":[{"browser_download_url":"https://github.com/app.apk.sha256"}]}"""
        )
        assertEquals("v1.0.6", release.tag)
        assertNull(release.apkUrl)
        assertNull(AppUpdater.parseRelease("""{"tag_name":"v1.0.6"}""").apkUrl)
    }
}
