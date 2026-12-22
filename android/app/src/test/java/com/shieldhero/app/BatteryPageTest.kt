package com.shieldhero.app

import com.shieldhero.app.domain.BuiltInLists
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryPageTest {
    @Test fun miuiBatterySaverPageMatches() {
        assertTrue(
            BuiltInLists.isBatteryChoicePage(
                "shieldhero no restrictions battery saver (recommended) restrict background apps restrict background activity",
            ),
        )
    }

    @Test fun androidAppBatteryUsagePageMatches() {
        assertTrue(BuiltInLists.isBatteryChoicePage("app battery usage shieldhero unrestricted optimized restricted"))
        assertTrue(BuiltInLists.isBatteryChoicePage("shieldhero unrestricted optimised restricted"))
    }

    @Test fun oldOptimisationDialogMatches() {
        assertTrue(BuiltInLists.isBatteryChoicePage("shieldhero optimize don't optimize done"))
    }

    @Test fun appInfoWithOnlyTheCurrentChoiceDoesNotMatch() {
        assertFalse(BuiltInLists.isBatteryChoicePage("app info shieldhero force stop uninstall battery saver no restrictions notifications"))
        assertFalse(BuiltInLists.isBatteryChoicePage("app info shieldhero app battery usage unrestricted storage"))
        assertFalse(BuiltInLists.isBatteryChoicePage("shieldhero don't optimize"))
    }

    @Test fun unrestrictedChoices() {
        assertTrue(BuiltInLists.isUnrestrictedChoice("no restrictions"))
        assertTrue(BuiltInLists.isUnrestrictedChoice("unrestricted"))
        assertTrue(BuiltInLists.isUnrestrictedChoice("don't optimize"))
        assertFalse(BuiltInLists.isUnrestrictedChoice("battery saver (recommended)"))
        assertFalse(BuiltInLists.isUnrestrictedChoice("restrict background activity"))
        assertFalse(BuiltInLists.isUnrestrictedChoice("optimized"))
        assertFalse(BuiltInLists.isUnrestrictedChoice("restricted"))
    }
}
