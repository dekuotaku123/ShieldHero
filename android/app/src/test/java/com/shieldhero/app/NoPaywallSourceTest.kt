package com.shieldhero.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Guards the "zero subscriptions / zero ads" rule at the source and dependency level. */
class NoPaywallSourceTest {
    private val forbiddenDeps = listOf("billingclient", "billing-ktx", "com.android.billingclient", "privacysandbox", "ads-adservices", "agconnect", "app-update", "play-services-ads", "firebase")
    private val forbiddenUi = Regex("(?i)\\b(premium|upgrade to|subscribe|subscription plan|paywall|free trial|go pro|unlock pro|pro version)\\b")

    @Test fun noBillingAdsOrUpdateSdks() {
        val catalog = File("../gradle/libs.versions.toml").readText()
        val build = File("build.gradle.kts").readText()
        forbiddenDeps.forEach {
            assertTrue("libs.versions.toml contains $it", !catalog.contains(it, ignoreCase = true))
            assertTrue("app/build.gradle.kts contains $it", !build.contains(it, ignoreCase = true))
        }
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(!manifest.contains("com.android.vending.BILLING"))
        assertTrue(!manifest.contains("ACCESS_ADSERVICES"))
    }

    @Test fun noPaywallCopyInSourcesOrResources() {
        val offenders = File("src/main").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, line -> val code = line.trim(); val isComment = code.startsWith("//") || code.startsWith("/*") || code.startsWith("*") || code.startsWith("<!--"); if (!isComment && forbiddenUi.containsMatchIn(line)) "${f.name}:${i + 1}: ${line.trim()}" else null } }
            .toList()
        assertTrue("Paywall-like copy found:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
