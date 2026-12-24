package com.shieldhero.app.domain

/**
 * Pure decisions behind "Hide NSFW posts on Reddit" (no Android types, unit-tested on the JVM):
 *  - which on-screen texts are Reddit's NSFW tag or its 18+ gate, without catching a post or
 *    comment that merely talks about "nsfw";
 *  - which Reddit search queries are explicit.
 */
object RedditGuard {

    /** A text this short that contains the word NSFW is a tag or a tag line ("NSFW", "NSFW · Spoiler"). */
    private const val SHORT_TAG = 40

    /** Longest line in which a separated "NSFW" counts as the tag ("r/sub · 5h · NSFW"). */
    private const val TAG_LINE = 160

    /** Longest content description (a whole post card read aloud) in which an upper-case NSFW counts. */
    private const val DESC_MAX = 400

    private const val GATE_MAX = 200
    private const val MAX_QUERY = 200

    private val WORD = Regex("(?i)(?<![\\p{L}\\p{N}])nsfw(?![\\p{L}\\p{N}])")
    private val UPPER = Regex("(?<![\\p{L}\\p{N}])NSFW(?![\\p{L}\\p{N}])")
    private val SEPARATORS = Regex("[·•‧∙|,;\\n()\\[\\]]")
    private val TAG_SEGMENTS = setOf(
        "nsfw", "nsfw post", "nsfw content", "nsfw community", "marked nsfw", "marked as nsfw", "nsfw 18+", "18+ nsfw",
    )
    private val GATE_WORDS = Regex("(?i)(18\\+|over 18|mature content|adult content)")
    private val GATE_CONTEXT = Regex("(?i)(communit|view|content|post)")

    /** True when [text] (a node's text) is Reddit's NSFW tag, alone or inside a short tag line. */
    fun isTag(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > TAG_LINE) return false
        if (t.length <= SHORT_TAG && WORD.containsMatchIn(t)) return true
        if (t.startsWith("NSFW ") || t.endsWith(" NSFW")) return true
        return segmentTag(t)
    }

    /** True when a content description (often a whole post card read aloud) carries the NSFW tag. */
    fun isDescTag(desc: String): Boolean {
        val d = desc.trim()
        if (d.isEmpty() || d.length > DESC_MAX) return false
        return isTag(d) || UPPER.containsMatchIn(d) || segmentTag(d)
    }

    /** Reddit's "this community / post is 18+ / mature content" gate. */
    fun isGate(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= GATE_MAX && GATE_WORDS.containsMatchIn(t) && GATE_CONTEXT.containsMatchIn(t)
    }

    /** True when a node with [text] and content description [desc] marks NSFW content. */
    fun isMarker(text: String, desc: String): Boolean =
        isTag(text) || isDescTag(desc) || isGate(text) || isGate(desc)

    private fun segmentTag(s: String): Boolean =
        s.split(SEPARATORS).any { seg -> seg.trim().trimEnd('.', ':').lowercase() in TAG_SEGMENTS }

    // ---- Reddit's own switches ----------------------------------------------------------------

    /** Longest switch label (with its subtitle) that is judged: longer text is a post, not a setting. */
    private const val SWITCH_LABEL_MAX = 200

    private const val ADULT = "(mature|nsfw|18\\+|adult|explicit)"
    // A setting's label starts with its verb; a post title that merely contains these words is not judged.
    private val SAFE_SEARCH = Regex("(?i)^safe\\s?search\\b")
    private val BLUR = Regex("(?i)^blur\\b.{0,40}$ADULT")
    private val SHOW = Regex("(?i)^(show|see|view|allow|display|include|i\\s?(am|'m|’m)\\s?over)\\b.{0,40}$ADULT")
    private val OVER_18 = Regex("(?i)^i\\s?(am|'m|’m)\\s?over\\s?(18|eighteen)\\b")

    // ---- Search's Safe Search dropdown ("Safe Search Off ⌃⌄") --------------------------------

    private val SAFE_SEARCH_SHOWN = Regex("(?i)^safe\\s?search\\s*[:·•\\-]?\\s*(on|off)\\b")
    private val SAFE_SEARCH_ON_OPTION = Regex("(?i)^(safe\\s?search\\s*[:·•\\-]?\\s*)?(on|turn\\s?on|turn\\s?on\\s?safe\\s?search|enabled?)\\b")

    /**
     * What a search screen's Safe Search control shows: false for "Safe Search Off", true for
     * "Safe Search On", null when [text] is not that control. Tolerates a trailing arrow or hint.
     */
    fun safeSearchShown(text: String): Boolean? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 80) return null
        val m = SAFE_SEARCH_SHOWN.find(t) ?: return null
        return m.groupValues[1].equals("on", ignoreCase = true)
    }

    /** The "On" choice in the menu that the Safe Search control opens. */
    fun isSafeSearchOnOption(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= 60 && SAFE_SEARCH_ON_OPTION.containsMatchIn(t)
    }

    /**
     * The state a Reddit switch labelled [label] must be in, or null when ShieldHero leaves it alone:
     * Safe search and "Blur mature images" on, "Show mature / NSFW content (I'm over 18)" off.
     * [maxLength]: longest label judged (shorter when the label is a lone text beside a switch).
     */
    fun requiredSwitchState(label: String, maxLength: Int = SWITCH_LABEL_MAX): Boolean? {
        val t = label.trim()
        if (t.isEmpty() || t.length > maxLength) return null
        return when {
            SAFE_SEARCH.containsMatchIn(t) -> true
            BLUR.containsMatchIn(t) -> true
            OVER_18.containsMatchIn(t) || SHOW.containsMatchIn(t) -> false
            else -> null
        }
    }

    // ---- Search ------------------------------------------------------------------------------

    /**
     * Explicit words of the page-text classifier that are too ambiguous to block a search on their own:
     * a rooster, Philip K. Dick, "cum laude", everyday swearing, game difficulty modes, uncut films.
     */
    private val SEARCH_AMBIGUOUS = setOf(
        "cock", "cocks", "dick", "dicks", "cum", "cumming", "fuck", "fucks", "fucking", "fucked",
        "hardcore", "uncensored", "tentacle", "whore", "whores",
    )

    /** Words that are an explicit search on Reddit even though page text needs more than one of them. */
    private val SEARCH_EXTRA = setOf("nude", "nudes", "gonewild", "r34", "nsfw")

    /** Run-together names (subreddits, sites) found inside a query with spaces and punctuation removed. */
    private val SEARCH_SUBSTRINGS = listOf(
        "nsfw", "hentai", "gonewild", "rule34", "onlyfans", "pornhub", "xvideos", "xhamster", "xnxx", "brazzers", "chaturbate",
    )

    /** Short words that start ordinary words ("analysis", "futari", "Nudeln"): not blocked while still being typed. */
    private val PREFIX_RISK = setOf("anal", "futa", "nude")

    /**
     * The explicit term in a Reddit search [query], or null when it is fine to search.
     * [ignore]: the user's allowlisted words (lower case). [typing]: the query is still being typed in
     * a focused box, so a word that may grow into an ordinary one is not judged until it is finished.
     */
    fun explicitSearchTerm(query: String, ignore: Set<String> = emptySet(), typing: Boolean = false): String? {
        val q = query.take(MAX_QUERY)
        if (q.isBlank()) return null
        val tokens = AdultContentClassifier.tokenize(q)
        val unfinished = if (typing && !q.last().isWhitespace()) tokens.lastOrNull() else null
        val terms = AdultContentClassifier.strongTermsIn(q, ignore).filter { it !in SEARCH_AMBIGUOUS } +
            tokens.filter { it in SEARCH_EXTRA && it !in ignore }
        terms.firstOrNull { !(it == unfinished && it in PREFIX_RISK) }?.let { return it }
        val compact = q.lowercase().filter { it.isLetterOrDigit() }
        val allowedCompact = ignore.map { a -> a.lowercase().filter { it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        return SEARCH_SUBSTRINGS.firstOrNull { s ->
            compact.contains(s) && allowedCompact.none { a -> a.contains(s) && compact.contains(a) }
        }
    }
}
