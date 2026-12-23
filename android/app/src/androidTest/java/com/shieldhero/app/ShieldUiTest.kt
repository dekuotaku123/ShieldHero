package com.shieldhero.app

import android.Manifest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.ui.navigation.Routes
import com.shieldhero.app.ui.navigation.ShieldRoot
import com.shieldhero.app.ui.theme.ShieldTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ShieldUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Isolated container: in-memory DB and throw-away preference files. */
    private val container = AppContainer(
        InstrumentationRegistry.getInstrumentation().targetContext,
        dbName = null,
        prefsFile = "ui_${UUID.randomUUID()}",
        secureFile = "ui_secure_${UUID.randomUUID()}",
    )

    private fun launch(onboardingDone: Boolean = true, setup: suspend () -> Unit = {}) {
        runBlocking {
            container.settings.setOnboardingDone(onboardingDone)
            setup()
        }
        rule.setContent {
            val s by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            s?.let { ShieldTheme(it.themeMode, it.dynamicColor, it.accent) { ShieldRoot(container, it) } }
        }
        rule.waitForIdle()
    }

    private fun waitFor(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun gone(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }
    private fun tab(route: String) { rule.onNodeWithTag("tab_$route").performClick(); waitFor("screen_$route") }

    @Test fun allFiveDestinationsRender() {
        launch()
        waitFor("screen_shield")
        listOf(Routes.BLOCKLIST, Routes.FOCUS, Routes.INSIGHTS, Routes.SETTINGS, Routes.SHIELD).forEach { tab(it) }
        assertEquals(5, Routes.tabs.size)
    }

    @Test fun protectionControlsLiveInSettings() {
        launch()
        tab(Routes.SETTINGS)
        waitFor("protection_card")
        rule.onNodeWithTag("content_scan_switch").assertExists()
        rule.onNodeWithTag("safesearch_locked").assertExists()
        rule.onNodeWithTag("reddit_nsfw_switch").assertExists()
        rule.onNodeWithTag("screen_settings").performScrollToNode(hasTestTag("unsupported_browsers_switch"))
        rule.onNodeWithTag("unsupported_browsers_switch").assertExists()
        rule.onNodeWithTag("screen_settings").performScrollToNode(hasTestTag("safe_add"))
        rule.onNodeWithTag("safe_add").assertExists()
    }

    @Test fun noPaywallAnywhere() {
        val forbidden = listOf("premium", "upgrade", "subscribe", "paywall", "free trial", "go pro", "unlock pro")
        Routes.all.forEach { r -> forbidden.forEach { assertFalse("route $r", r.contains(it, ignoreCase = true)) } }
        launch()
        listOf(Routes.SHIELD, Routes.BLOCKLIST, Routes.FOCUS, Routes.INSIGHTS, Routes.SETTINGS).forEach { route ->
            tab(route)
            forbidden.forEach { word ->
                assertTrue("'$word' on $route", rule.onAllNodes(hasText(word, substring = true, ignoreCase = true)).fetchSemanticsNodes().isEmpty())
            }
        }
    }

    @Test fun onboardingCardsReflectPermissionState() {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(InstrumentationRegistry.getInstrumentation().targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val accessibilityExpected = if (com.shieldhero.app.services.Permissions.isGranted(ctx, com.shieldhero.app.services.SetupItem.ACCESSIBILITY)) "Active" else "Needs setup"
        launch(onboardingDone = false)
        waitFor("onboarding")
        rule.onNode(hasTestTag("status_ACCESSIBILITY"), useUnmergedTree = true).assert(hasAnyDescendant(hasText(accessibilityExpected)))
        rule.onNodeWithTag("onboarding").performScrollToNode(hasTestTag("status_NOTIFICATIONS"))
        rule.onNode(hasTestTag("status_NOTIFICATIONS"), useUnmergedTree = true).assert(hasAnyDescendant(hasText("Active")))
        // Xiaomi-only step: present exactly when the device is a Xiaomi/Redmi/POCO.
        val xiaomiCards = rule.onAllNodes(hasTestTag("setup_card_AUTOSTART")).fetchSemanticsNodes().size
        if (!com.shieldhero.app.services.XiaomiAutostart.isXiaomi()) assertEquals(0, xiaomiCards)
        rule.onNodeWithTag("onboarding").performScrollToNode(hasTestTag("onboarding_done"))
        rule.onNodeWithTag("onboarding_done").performClick()
        waitFor("screen_shield")
        assertTrue(runBlocking { container.settings.current().onboardingDone })
    }

    @Test fun addSearchToggleDeleteDomain() {
        // Protection off: removing rules is then not a protected change (that is tested separately).
        launch { container.settings.setProtectionEnabled(false) }
        tab(Routes.BLOCKLIST)
        rule.onNodeWithTag("blocklist_tab_WEBSITES").performClick()
        rule.onNodeWithTag("add_fab").performClick()
        waitFor("add_input")
        rule.onNodeWithTag("add_input").performTextInput("https://www.example-test.com/path")
        rule.onNodeWithTag("add_confirm").performClick()
        waitFor("rule_row_example-test.com")
        assertEquals(listOf("example-test.com"), runBlocking { container.db.ruleDao().getAll().filter { it.type == RuleType.DOMAIN }.map { it.value } })

        rule.onNodeWithTag("search_field").performTextInput("zzz")
        gone("rule_row_example-test.com")
        rule.onNodeWithTag("search_field").performTextClearance()
        rule.onNodeWithTag("search_field").performTextInput("example")
        waitFor("rule_row_example-test.com")

        rule.onNodeWithTag("rule_toggle_example-test.com").performClick()
        rule.waitUntil(10_000) { runBlocking { container.db.ruleDao().getAll().single().enabled.not() } }

        rule.onNodeWithTag("rule_delete_example-test.com").performClick()
        gone("rule_row_example-test.com")
        assertTrue(runBlocking { container.db.ruleDao().getAll().isEmpty() })
    }

    @Test fun addAndDeleteKeyword() {
        // Protection off: removing rules is then not a protected change (that is tested separately).
        launch { container.settings.setProtectionEnabled(false) }
        tab(Routes.BLOCKLIST)
        rule.onNodeWithTag("blocklist_tab_KEYWORDS").performClick()
        rule.onNodeWithTag("add_fab").performClick()
        waitFor("add_input")
        rule.onNodeWithTag("add_input").performTextInput("gambling")
        rule.onNodeWithTag("add_confirm").performClick()
        waitFor("rule_row_gambling")
        assertEquals(RuleType.KEYWORD, runBlocking { container.db.ruleDao().getAll().single().type })
        rule.onNodeWithTag("rule_delete_gambling").performClick()
        gone("rule_row_gambling")
    }

    @Test fun createProfile() {
        launch()
        tab(Routes.FOCUS)
        rule.onNodeWithTag("screen_focus").performScrollToNode(hasTestTag("new_profile"))
        rule.onNodeWithTag("new_profile").performClick()
        rule.onNodeWithTag("profile_name_input").performTextInput("Deep Work")
        rule.onNodeWithTag("profile_create").performClick()
        rule.onNodeWithTag("screen_focus").performScrollToNode(hasTestTag("profile_card_Deep Work"))
        rule.onNodeWithTag("profile_card_Deep Work").assertIsDisplayed()
        assertEquals("Deep Work", runBlocking { container.db.profileDao().getAll().single().name })
    }

    @Test fun linesStartOneDayWaitInsteadOfUnlocking() {
        launch()
        waitFor("screen_shield")
        rule.onNodeWithTag("screen_shield").performScrollToNode(hasTestTag("protection_switch"))
        rule.onNodeWithTag("protection_switch").performClick()
        waitFor("unlock_dialog")
        // Still protected while the dialog is up.
        assertTrue(runBlocking { container.settings.current().protectionEnabled })
        waitFor("challenge_text")
        rule.waitUntil(10_000) { challengeText().isNotBlank() }
        val text = challengeText()
        assertTrue("challenge is 200+ words", text.split(Regex("\\s+")).count { it.isNotBlank() } >= 200)
        rule.onNodeWithTag("unlock_confirm").assertIsNotEnabled()

        // Pasting the whole text at once is refused.
        rule.onNodeWithTag("challenge_input").performTextInput(text)
        rule.onNodeWithTag("unlock_confirm").assertIsNotEnabled()
        assertTrue(rule.onNodeWithTag("challenge_input").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.isNullOrEmpty())

        // Typing it word by word works.
        text.split(Regex("\\s+")).filter { it.isNotBlank() }.forEach { w -> rule.onNodeWithTag("challenge_input").performTextInput("$w ") }
        rule.onNodeWithTag("unlock_confirm").assertIsEnabled().performClick()
        // Typing only starts the wait: protection stays on.
        rule.waitUntil(10_000) { runBlocking { container.settings.current().unlockRequests.any { it.key == "Turn off protection" && it.requestedAt > 0 } } }
        assertTrue(runBlocking { container.settings.current().protectionEnabled })
        // The request is for that change only: pausing still needs its own.
        assertEquals(
            com.shieldhero.app.domain.UnlockDecision.ChallengeRequired,
            runBlocking { container.guard.decision(com.shieldhero.app.domain.UnlockRequests.PAUSE_KEY) },
        )
    }

    @Test fun strictModeCannotBeUnlocked() {
        launch { container.settings.setStrictEnabled(true) }
        waitFor("screen_shield")
        rule.onNodeWithTag("screen_shield").performScrollToNode(hasTestTag("protection_switch"))
        rule.onNodeWithTag("protection_switch").performClick()
        waitFor("unlock_dialog")
        rule.onAllNodesWithTag("unlock_confirm").assertCountEquals(0)
        rule.onAllNodesWithTag("challenge_input").assertCountEquals(0)
        assertTrue(runBlocking { container.settings.current().protectionEnabled })
    }

    private fun challengeText(): String =
        rule.onNodeWithTag("challenge_text").fetchSemanticsNode().config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString("") { it.text }
}
