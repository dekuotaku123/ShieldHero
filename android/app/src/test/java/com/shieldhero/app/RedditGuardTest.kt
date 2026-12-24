package com.shieldhero.app

import com.shieldhero.app.domain.AdultContentClassifier
import com.shieldhero.app.domain.RedditGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedditGuardTest {

    @Test fun shortTagIsAMarker() {
        assertTrue(RedditGuard.isTag("NSFW"))
        assertTrue(RedditGuard.isTag("nsfw"))
        assertTrue(RedditGuard.isTag(" NSFW · Spoiler "))
    }

    @Test fun tagInsideALongerMetaLineIsAMarker() {
        assertTrue(RedditGuard.isTag("r/SomeLongCommunityName · Posted by u/someone_else_here · 5h · NSFW"))
        assertTrue(RedditGuard.isTag("r/SomeLongCommunityName • 5h • nsfw • 1.2k upvotes • 300 comments"))
        assertTrue(RedditGuard.isTag("NSFW r/SomeLongCommunityName posted by u/someone_else 5h ago"))
    }

    @Test fun postBodyThatDiscussesNsfwIsNotATag() {
        val body = "Does anyone know how to turn off the nsfw filter in the app settings? I keep seeing blurred images and it's annoying"
        assertFalse(RedditGuard.isTag(body))
        assertFalse(RedditGuard.isMarker(body, ""))
        val essay = "I think the mods should be stricter about what gets marked nsfw here, because a lot of art posts get flagged for no reason at all and it hurts small artists"
        assertFalse(RedditGuard.isMarker(essay, essay))
        assertFalse(RedditGuard.isTag("nsfwatchers community")) // not the word on its own
    }

    @Test fun cardDescriptionWithUpperCaseTagIsAMarker() {
        val desc = "Post by u/someone in r/somewhere, NSFW, Title: my picture, 120 upvotes, 14 comments"
        assertTrue(RedditGuard.isDescTag(desc))
        assertTrue(RedditGuard.isMarker("", desc))
        assertFalse(RedditGuard.isDescTag("x".repeat(500) + " NSFW"))
    }

    @Test fun ageGateIsAMarker() {
        assertTrue(RedditGuard.isMarker("This community contains mature content. View community?", ""))
        assertTrue(RedditGuard.isMarker("", "You must be over 18 to view this post"))
        assertFalse(RedditGuard.isMarker("Rated 18+ by my friends", "")) // no gate wording
    }

    @Test fun explicitSearchesAreCaught() {
        assertEquals("porn", RedditGuard.explicitSearchTerm("porn"))
        assertEquals("hentai", RedditGuard.explicitSearchTerm("Hentai memes"))
        assertNotNull(RedditGuard.explicitSearchTerm("p0rn"))
        assertNotNull(RedditGuard.explicitSearchTerm("nudes"))
        assertNotNull(RedditGuard.explicitSearchTerm("r/gonewild"))
        assertNotNull(RedditGuard.explicitSearchTerm("hentaimemes"))
        assertNotNull(RedditGuard.explicitSearchTerm("nsfw_gif"))
        assertNotNull(RedditGuard.explicitSearchTerm("big boobs"))
    }

    @Test fun ordinarySearchesPass() {
        assertNull(RedditGuard.explicitSearchTerm("cats"))
        assertNull(RedditGuard.explicitSearchTerm("Philip K Dick books"))
        assertNull(RedditGuard.explicitSearchTerm("cock fighting history"))
        assertNull(RedditGuard.explicitSearchTerm("hardcore minecraft"))
        assertNull(RedditGuard.explicitSearchTerm("magna cum laude"))
        assertNull(RedditGuard.explicitSearchTerm("EarthPorn"))
        assertNull(RedditGuard.explicitSearchTerm("xxxtentacion"))
        assertNull(RedditGuard.explicitSearchTerm("data analysis"))
        assertNull(RedditGuard.explicitSearchTerm(""))
    }

    @Test fun wordThatMayStillGrowIsNotJudgedWhileTyping() {
        assertNull(RedditGuard.explicitSearchTerm("data anal", typing = true))
        assertNotNull(RedditGuard.explicitSearchTerm("data anal ", typing = true))
        assertNotNull(RedditGuard.explicitSearchTerm("data anal", typing = false))
        assertNotNull(RedditGuard.explicitSearchTerm("porn", typing = true))
    }

    @Test fun allowlistedWordsAreRespected() {
        assertNull(RedditGuard.explicitSearchTerm("hentai", ignore = setOf("hentai")))
        assertNull(RedditGuard.explicitSearchTerm("nsfw", ignore = setOf("nsfw")))
        assertNull(RedditGuard.explicitSearchTerm("nsfwart", ignore = setOf("nsfwart")))
    }

    @Test fun strongTermsInListsOnlyStrongTerms() {
        assertEquals(listOf("porn"), AdultContentClassifier.strongTermsIn("sexy porn"))
        assertTrue(AdultContentClassifier.strongTermsIn("free porn videos").containsAll(listOf("porn", "free porn")))
        assertTrue(AdultContentClassifier.strongTermsIn("porn", ignore = setOf("porn")).isEmpty())
    }

    @Test fun safeSearchAndBlurMustBeOn() {
        assertEquals(true, RedditGuard.requiredSwitchState("Safe search"))
        assertEquals(true, RedditGuard.requiredSwitchState("Safe Search"))
        assertEquals(true, RedditGuard.requiredSwitchState("SafeSearch"))
        assertEquals(true, RedditGuard.requiredSwitchState("Blur mature images and media"))
        assertEquals(true, RedditGuard.requiredSwitchState("Blur NSFW images"))
    }

    @Test fun showingMatureContentMustBeOff() {
        assertEquals(false, RedditGuard.requiredSwitchState("Show mature content (I'm over 18)"))
        assertEquals(false, RedditGuard.requiredSwitchState("Show NSFW content (I'm over 18)"))
        assertEquals(false, RedditGuard.requiredSwitchState("Show mature content (I'm over 18), See NSFW content in your feeds and in search"))
        assertEquals(false, RedditGuard.requiredSwitchState("Show NSFW results"))
    }

    @Test fun otherSwitchesAndPostTitlesAreLeftAlone() {
        assertNull(RedditGuard.requiredSwitchState("Autoplay videos"))
        assertNull(RedditGuard.requiredSwitchState("Dark mode"))
        assertNull(RedditGuard.requiredSwitchState("NSFW"))
        assertNull(RedditGuard.requiredSwitchState("Why does the app keep showing me mature content?"))
        assertNull(RedditGuard.requiredSwitchState("Unblur NSFW images"))
        assertNull(RedditGuard.requiredSwitchState("Show mature content", maxLength = 10))
        assertNull(RedditGuard.requiredSwitchState("Show " + "x".repeat(60) + " mature content"))
    }

    @Test fun safeSearchDropdownStateIsRead() {
        assertEquals(false, RedditGuard.safeSearchShown("Safe Search Off"))
        assertEquals(false, RedditGuard.safeSearchShown("Safe Search Off ⌃⌄"))
        assertEquals(false, RedditGuard.safeSearchShown("Safe search: off, double tap to change"))
        assertEquals(true, RedditGuard.safeSearchShown("Safe Search On"))
        assertNull(RedditGuard.safeSearchShown("Safe search"))
        assertNull(RedditGuard.safeSearchShown("Chloe surreal"))
        assertNull(RedditGuard.safeSearchShown("Is safe search off by default? " + "x".repeat(80)))
    }

    @Test fun safeSearchMenuOnChoiceIsFound() {
        assertTrue(RedditGuard.isSafeSearchOnOption("On"))
        assertTrue(RedditGuard.isSafeSearchOnOption("Safe Search On"))
        assertTrue(RedditGuard.isSafeSearchOnOption("On (recommended)"))
        assertTrue(RedditGuard.isSafeSearchOnOption("Turn on safe search"))
        assertFalse(RedditGuard.isSafeSearchOnOption("Off"))
        assertFalse(RedditGuard.isSafeSearchOnOption("Only show communities"))
        assertFalse(RedditGuard.isSafeSearchOnOption("Online"))
    }

    @Test fun overEighteenSwitchMustBeOff() {
        assertEquals(false, RedditGuard.requiredSwitchState("I'm over 18"))
        assertEquals(false, RedditGuard.requiredSwitchState("I am over eighteen and willing to view adult content"))
    }

    @Test fun mediaViewerTagIsAMarker() {
        // The full-screen viewer shows "u/name · NSFW" under the picture.
        assertTrue(RedditGuard.isMarker("u/DSCholly · NSFW", ""))
        assertTrue(RedditGuard.isMarker("NSFW", ""))
    }
}
