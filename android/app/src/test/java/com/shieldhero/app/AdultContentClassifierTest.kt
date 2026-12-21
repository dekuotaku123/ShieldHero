package com.shieldhero.app

import com.shieldhero.app.domain.AdultContentClassifier
import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.model.ContentSensitivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdultContentClassifierTest {

    // Typical listing page of an adult comic site whose domain gives nothing away.
    private val comicSite = """
        Home  Latest  Popular  Categories  Artists  Tags
        Free Porn Comics and Sex Comics updated daily
        This website contains adult content. You must be 18 or older to enter.
        Milf comics · Incest stories · 3D Porn · Hentai · Cartoon porn · Big tits · Anal
        New: Stepmom's secret part 4 — XXX comic, uncensored
        Read the hottest adult comics online, free porn comics in HD
    """.trimIndent()

    private val sexEd = """
        Sex education helps teenagers understand puberty, consent and sexual health.
        Sexual health clinics provide confidential advice about contraception and
        sexually transmitted infections. Talking about sex with your doctor is normal.
        Adults should explain consent and healthy relationships to young people.
    """.trimIndent()

    private val news = """
        Parliament debated a new online safety bill on Tuesday. The bill would require
        age verification for adult websites. Critics say the rules on explicit content
        are too vague, while campaigners argue that children need stronger protection.
    """.trimIndent()

    private val cooking = """
        Hot and sour soup: heat the oil, add mushrooms, tofu and bamboo shoots. Season with
        vinegar and white pepper. Serve hot. Mature cheddar works well in the side salad.
    """.trimIndent()

    private val novel = """
        Call me Ishmael. Moby Dick, the white whale, haunted Captain Ahab. The cook served
        the crew; a cock crowed at dawn in the harbour as Dick the cabin boy climbed the mast.
    """.trimIndent()

    @Test fun explicitComicSiteIsBlockedAtEverySensitivity() {
        ContentSensitivity.entries.forEach { level ->
            val v = AdultContentClassifier.classify(comicSite, level)
            assertTrue("$level score=${v.score} strong=${v.strongTerms}", v.explicit)
        }
    }

    @Test fun benignPagesPassAtBalanced() {
        listOf(sexEd, news, cooking, novel).forEach { text ->
            val v = AdultContentClassifier.classify(text, ContentSensitivity.BALANCED)
            assertFalse("score=${v.score} strong=${v.strongTerms} for: ${text.take(40)}", v.explicit)
        }
    }

    @Test fun benignPagesPassEvenAtStrict() {
        listOf(sexEd, news, cooking, novel).forEach { text ->
            assertFalse(text.take(40), AdultContentClassifier.classify(text, ContentSensitivity.STRICT).explicit)
        }
    }

    @Test fun repetitionOfOneWordIsCapped() {
        val spam = "porn ".repeat(500)
        val v = AdultContentClassifier.classify(spam, ContentSensitivity.BALANCED)
        assertFalse("a single repeated term must not trigger on its own", v.explicit)
    }

    @Test fun leetspeakAndAccentsAreNormalised() {
        val text = "P0RN c0mics, h3ntai, f*ck, s3x st0ries, mílf, xxx, ánal, uncens0red"
        val tokens = AdultContentClassifier.tokenize(text)
        assertTrue(tokens.containsAll(listOf("porn", "comics", "hentai", "milf", "anal", "uncensored")))
        assertTrue(AdultContentClassifier.classify(text, ContentSensitivity.BALANCED).explicit)
    }

    @Test fun strictCatchesMilderPagesThatBalancedLets() {
        val mild = "Hot nude pics and erotica. NSFW. Sexy lingerie gallery, topless babes."
        assertTrue(AdultContentClassifier.classify(mild, ContentSensitivity.STRICT).explicit)
        assertFalse(AdultContentClassifier.classify(mild, ContentSensitivity.RELAXED).explicit)
    }

    @Test fun ageGateLowersDistinctTermRequirement() {
        val gated = "Adults only. You must be 18 to enter. Hentai and porn comics, erotic stories, nude art, sexy, kinky"
        val v = AdultContentClassifier.classify(gated, ContentSensitivity.BALANCED)
        assertTrue(v.gatePhrase)
        assertTrue("score=${v.score} strong=${v.strongTerms}", v.explicit)
    }

    @Test fun braveIsASupportedBrowserAndSearchEnginesAreGeneralPurpose() {
        assertTrue(BuiltInLists.isSupportedBrowser("com.brave.browser"))
        assertTrue(BuiltInLists.isSupportedBrowser("com.brave.browser_beta"))
        assertTrue(BuiltInLists.isSupportedBrowser("com.brave.browser_nightly"))
        assertFalse(BuiltInLists.isSupportedBrowser("com.example.randombrowser"))
        assertTrue(BuiltInLists.isGeneralPurpose("google.co.uk"))
        assertTrue(BuiltInLists.isGeneralPurpose("duckduckgo.com"))
        assertFalse(BuiltInLists.isGeneralPurpose("fsicomics.com"))
    }

    @Test fun hentaiStreamingPageIsDetectedOnAnUnknownDomain() {
        val page = """
            anime-reels.example/watch/Sare Tsuma wa Ubawaretai 2
            Sare Tsuma wa Ubawaretai Episode 2 · Watch hentai online free, uncensored hentai stream in 1080p
            Tags: netorare, oppai, nakadashi, paizuri
            Related: Free hentai · Hentai episode list · Latest uploads
        """.trimIndent()
        val v = AdultContentClassifier.classify(page, ContentSensitivity.BALANCED)
        assertTrue("score=${v.score} strong=${v.strongTerms}", v.explicit)
    }
}
