package com.shieldhero.app.domain

import com.shieldhero.app.domain.model.ContentSensitivity
import java.text.Normalizer

/**
 * On-device classifier for the *visible text* of a web page.
 *
 * Domain and URL lists miss sites whose name is innocent but whose content is explicit
 * (adult comic sites, mirrors, new domains). This scores the page text against a weighted
 * vocabulary instead. Two guards keep false positives down:
 *  - each term counts at most [MAX_HITS_PER_TERM] times, so one word repeated on a
 *    sex-education or news page can't push the score up on its own;
 *  - a page must contain several *distinct* strongly explicit terms, not just a high score.
 *
 * Pure Kotlin, no Android dependencies, so it is unit-tested on the JVM.
 */
object AdultContentClassifier {

    data class Verdict(
        val explicit: Boolean,
        val score: Int,
        val strongTerms: Set<String>,
        val gatePhrase: Boolean,
    )

    private data class Term(val weight: Int, val strong: Boolean, val gate: Boolean = false)

    private const val MAX_HITS_PER_TERM = 3
    private const val MAX_TOKENS = 12_000
    private const val MAX_PHRASE_WORDS = 5

    private val STRONG = listOf(
        "porn", "porno", "pornography", "pornographic", "pornstar", "pornstars", "xxx", "nsfw",
        "hentai", "doujin", "doujinshi", "ecchi", "ahegao", "futanari", "futa", "rule34", "yaoi", "lolicon", "shotacon",
        "oppai", "netorare", "paizuri", "nakadashi", "eroge", "hanime", "bakunyuu", "chikan", "tentacle",
        "blowjob", "blowjobs", "handjob", "handjobs", "cumshot", "cumshots", "creampie", "gangbang", "bukkake",
        "deepthroat", "milf", "milfs", "dilf", "cum", "cumming", "pussy", "pussies", "cock", "cocks", "dick", "dicks",
        "tits", "titties", "boobs", "slut", "sluts", "whore", "whores", "horny", "bdsm", "onlyfans", "camgirl",
        "camgirls", "incest", "stepsis", "stepsister", "stepmom", "stepbro", "stepbrother", "stepdaughter",
        "threesome", "orgy", "orgies", "fuck", "fucks", "fucking", "fucked", "dildo", "dildos", "anal", "erotica",
        "smut", "lewd", "uncensored", "nympho", "squirting", "cuckold", "hardcore", "softcore", "pegging",
        "sex comics", "sex comic", "porn comics", "porn comic", "adult comics", "adult comic", "xxx comics",
        "erotic comics", "sex video", "sex videos", "sex story", "sex stories", "sex games", "sex game",
        "cartoon porn", "toon porn", "3d porn", "free porn", "nude pics", "naked girls",
        "watch hentai", "hentai stream", "hentai online", "free hentai", "hentai video", "hentai videos",
        "uncensored hentai", "hentai episode", "hentai anime", "hentai manga",
    )

    private val MEDIUM = listOf(
        "nude", "nudes", "naked", "nudity", "erotic", "sexy", "nipple", "nipples", "breasts", "masturbation",
        "masturbate", "masturbating", "orgasm", "orgasms", "fetish", "fetishes", "bondage", "stripper", "strippers",
        "escort", "escorts", "hookup", "hookups", "sexual", "seduce", "seduced", "seduction", "lingerie", "busty",
        "kinky", "kink", "taboo", "submissive", "dominatrix", "voyeur", "panties", "topless", "bikini",
    )

    private val WEAK = mapOf("sex" to 2, "adult" to 1, "adults" to 1, "mature" to 1, "hot" to 1, "babe" to 1, "babes" to 1)

    private val GATE = listOf(
        "adults only", "adult content", "explicit content", "sexually explicit", "you must be 18", "must be 18",
        "18 years or older", "18 years of age", "over 18", "18 or older", "i am 18", "18 and over", "age verification",
        "mature content", "nsfw content",
    )

    private val LEXICON: Map<String, Term> = buildMap {
        WEAK.forEach { (k, w) -> put(k, Term(w, strong = false)) }
        MEDIUM.forEach { put(it, Term(3, strong = false)) }
        STRONG.forEach { put(it, Term(5, strong = true)) }
        GATE.forEach { put(it, Term(4, strong = false, gate = true)) }
    }

    private val TOKEN = Regex("[\\p{L}\\p{N}@$]+")
    private val MARKS = Regex("\\p{Mn}+")
    private val LEET = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '@' to 'a', '$' to 's')

    /** Lower-case, strip accents, and undo simple leetspeak (p0rn, s3x) inside words that contain letters. */
    internal fun tokenize(text: String): List<String> {
        val plain = MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFKD), "").lowercase()
        val out = ArrayList<String>()
        for (m in TOKEN.findAll(plain)) {
            val raw = m.value
            val token = if (raw.any { it.isLetter() } && raw.any { it in LEET }) raw.map { LEET[it] ?: it }.joinToString("") else raw
            out += token.trim('@', '$')
            if (out.size >= MAX_TOKENS) break
        }
        return out.filter { it.isNotEmpty() }
    }

    /**
     * The strongly explicit terms (single words and short phrases) in a short [text], such as a
     * search query, in the order they appear. [ignore]: allowlisted words/phrases (lower case).
     */
    fun strongTermsIn(text: String, ignore: Set<String> = emptySet()): List<String> {
        val tokens = tokenize(text)
        val out = LinkedHashSet<String>()
        for (i in tokens.indices) {
            val sb = StringBuilder()
            for (n in 0 until MAX_PHRASE_WORDS) {
                val j = i + n
                if (j >= tokens.size) break
                if (n > 0) sb.append(' ')
                sb.append(tokens[j])
                val phrase = sb.toString()
                if (LEXICON[phrase]?.strong == true && phrase !in ignore) out += phrase
            }
        }
        return out.toList()
    }

    /** [ignore]: allowlisted words/phrases (lower case) that never count. */
    fun classify(text: String, sensitivity: ContentSensitivity = ContentSensitivity.BALANCED, ignore: Set<String> = emptySet()): Verdict {
        val tokens = tokenize(text)
        val counts = HashMap<String, Int>()
        for (i in tokens.indices) {
            val sb = StringBuilder()
            for (n in 0 until MAX_PHRASE_WORDS) {
                val j = i + n
                if (j >= tokens.size) break
                if (n > 0) sb.append(' ')
                sb.append(tokens[j])
                val phrase = sb.toString()
                if (phrase in LEXICON && phrase !in ignore) counts[phrase] = (counts[phrase] ?: 0) + 1
            }
        }
        var score = 0
        val strong = HashSet<String>()
        var gate = false
        for ((phrase, count) in counts) {
            val term = LEXICON.getValue(phrase)
            score += term.weight * minOf(count, MAX_HITS_PER_TERM)
            if (term.strong) strong += phrase
            if (term.gate) gate = true
        }
        // An age gate lowers the bar for how many distinct explicit terms are needed.
        val (minScore, minStrong) = when (sensitivity) {
            ContentSensitivity.RELAXED -> 50 to 5
            ContentSensitivity.BALANCED -> 30 to 3
            ContentSensitivity.STRICT -> 16 to 2
        }
        val needStrong = if (gate) (minStrong - 1).coerceAtLeast(1) else minStrong
        return Verdict(score >= minScore && strong.size >= needStrong, score, strong, gate)
    }
}
