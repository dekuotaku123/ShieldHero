package com.shieldhero.app

import com.shieldhero.app.services.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicTest {
    private fun release(tag: String, apk: String? = "ShieldHero-${tag.removePrefix("v")}.apk", draft: Boolean = false, pre: Boolean = false) = """
        {"tag_name": "$tag", "name": "ShieldHero ${tag.removePrefix("v")}", "body": "Fixes", "draft": $draft, "prerelease": $pre,
         "html_url": "https://github.com/dekuotaku123/ShieldHero/releases/tag/$tag", "extra": 1,
         "assets": [${if (apk == null) "" else """{"name": "$apk", "size": 9000000, "browser_download_url": "https://github.com/dekuotaku123/ShieldHero/releases/download/$tag/$apk"}"""}]}
    """.trimIndent()

    private fun list(vararg r: String) = "[" + r.joinToString(",") + "]"

    @Test fun versionsCompareNumerically() {
        assertTrue(UpdateLogic.compare("1.10.0", "1.9.9") > 0)
        assertTrue(UpdateLogic.compare("v1.4.4", "1.4.3") > 0)
        assertEquals(0, UpdateLogic.compare("1.4", "1.4.0"))
        assertTrue(UpdateLogic.compare("1.4.3", "1.4.3.1") < 0)
        assertTrue(UpdateLogic.compare("garbage", "1.0") < 0)
    }

    @Test fun newestAndroidReleaseIsOffered() {
        val json = list(release("pc-v9.0.0"), release("v1.4.3"), release("v1.5.0"), release("v1.4.9"))
        val u = UpdateLogic.newestUpdate(json, "1.4.3")
        assertNotNull(u)
        assertEquals("1.5.0", u!!.version)
        assertTrue(u.apkUrl.endsWith("/v1.5.0/ShieldHero-1.5.0.apk"))
        assertEquals(9000000L, u.apkSize)
    }

    @Test fun windowsReleasesAreIgnored() {
        assertNull(UpdateLogic.newestUpdate(list(release("pc-v2.0.0", "ShieldHeroPC.apk")), "1.4.3"))
    }

    @Test fun upToDateOrOlderGivesNothing() {
        assertNull(UpdateLogic.newestUpdate(list(release("v1.4.3"), release("v1.4.0")), "1.4.3"))
    }

    @Test fun draftsPrereleasesAndReleasesWithoutApkAreSkipped() {
        val json = list(release("v2.0.0", draft = true), release("v1.9.0", pre = true), release("v1.8.0", apk = null), release("v1.5.0"))
        assertEquals("1.5.0", UpdateLogic.newestUpdate(json, "1.4.3")!!.version)
    }

    @Test fun storedUpdateRoundTrips() {
        val u = UpdateLogic.newestUpdate(list(release("v1.5.0")), "1.4.3")!!
        assertEquals(u, UpdateLogic.decode(UpdateLogic.encode(u)))
        assertNull(UpdateLogic.decode("not json"))
    }

    @Test fun backgroundInstallIsSilentOnlyWhereAndroidAllowsIt() {
        fun step(sdk: Int = 34, allowed: Boolean = true, refused: Boolean = false, onScreen: Boolean = false) =
            UpdateLogic.nextStep(sdk, allowed, refused, onScreen)
        assertEquals(UpdateLogic.Step.INSTALL, step())
        assertEquals(UpdateLogic.Step.INSTALL, step(sdk = 31))
        assertEquals(UpdateLogic.Step.WAIT, step(onScreen = true))
        assertEquals(UpdateLogic.Step.ASK, step(sdk = 30))
        assertEquals(UpdateLogic.Step.ASK, step(allowed = false))
        assertEquals(UpdateLogic.Step.ASK, step(refused = true, onScreen = true))
    }

    @Test fun onlyGitHubHostsAreTrusted() {
        assertTrue(UpdateLogic.isTrustedDownloadHost("github.com"))
        assertTrue(UpdateLogic.isTrustedDownloadHost("objects.githubusercontent.com"))
        assertTrue(UpdateLogic.isTrustedDownloadHost("release-assets.githubusercontent.com"))
        assertFalse(UpdateLogic.isTrustedDownloadHost("evil.com"))
        assertFalse(UpdateLogic.isTrustedDownloadHost("github.com.evil.com"))
        assertFalse(UpdateLogic.isTrustedDownloadHost(null))
    }
}
