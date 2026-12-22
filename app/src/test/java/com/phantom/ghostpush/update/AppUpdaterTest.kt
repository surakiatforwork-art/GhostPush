package com.phantom.ghostpush.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun comparesSemanticAndBetaVersions() {
        assertTrue(AppUpdater.isNewer("v1.0.1", "1.0.0"))
        assertTrue(AppUpdater.isNewer("v1.1.0", "1.0.9"))
        assertTrue(AppUpdater.isNewer("v1.0.1", "1.0.1-beta.2"))
        assertFalse(AppUpdater.isNewer("v1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewer("v0.9.9", "1.0.0"))
    }

    @Test
    fun parsesValidGithubReleaseAndVerifiesUrl() {
        val digest = "sha256:" + "a".repeat(64)
        val json = JSONObject()
            .put("tag_name", "v1.1.0")
            .put("draft", false)
            .put("prerelease", false)
            .put("body", "Fix CJ store name")
            .put(
                "assets",
                JSONArray().put(
                    JSONObject()
                        .put("name", "GhostPush-v1.1.0.apk")
                        .put("browser_download_url", "https://github.com/${AppUpdater.REPO}/releases/download/v1.1.0/GhostPush-v1.1.0.apk")
                        .put("size", 180_000_000L)
                        .put("digest", digest)
                )
            )

        val rel = AppUpdater.parseReleaseJson(json, "1.0.0")
        assertNotNull(rel)
        assertEquals("1.1.0", rel!!.version)
        assertEquals("a".repeat(64), rel.expectedSha256)

        // Same version returns null
        assertNull(AppUpdater.parseReleaseJson(json, "1.1.0"))
    }
}
