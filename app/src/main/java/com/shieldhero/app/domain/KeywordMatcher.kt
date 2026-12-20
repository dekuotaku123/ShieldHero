package com.shieldhero.app.domain

import com.shieldhero.app.domain.model.KeywordMode
import java.net.URLDecoder

data class KeywordRule(val id: Long, val pattern: String, val mode: KeywordMode)

/**
 * Matches URL / page text against keyword rules. Invalid regexes are skipped and never throw.
 * Input is capped in length so a bad regex cannot hang the accessibility thread.
 */
/**
 * [allowed]: allowlisted words/phrases. Rules equal to one are dropped (also in run-together
 * form, so allowing "lana rhoades" drops "lanarhoades"), and the phrases are cut out of the
 * text before matching, so allowing "essex" stops a "sex" substring rule from firing on it.
 */
class KeywordMatcher(rules: Collection<KeywordRule>, allowed: Collection<String> = emptyList()) {
    private val allowedNorm: Set<String> = allowed.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    private val allowedCompact: Set<String> = allowedNorm.map { it.replace(" ", "") }.toSet()
    private val allowedRegex: Regex? = allowedNorm.takeIf { it.isNotEmpty() }
        ?.sortedByDescending { it.length }
        ?.joinToString("|") { p -> p.split(' ').joinToString("[\\s\\-_+]+") { Regex.escape(it) } }
        ?.let { Regex(it, RegexOption.IGNORE_CASE) }

    fun isAllowed(pattern: String): Boolean {
        val p = pattern.trim().lowercase()
        return p in allowedNorm || p.replace(" ", "") in allowedCompact
    }

    private val compiled: List<Pair<KeywordRule, (String) -> Boolean>>
    val invalidRules: List<KeywordRule>

    init {
        val ok = mutableListOf<Pair<KeywordRule, (String) -> Boolean>>()
        val bad = mutableListOf<KeywordRule>()
        for (rule in rules) {
            if (isAllowed(rule.pattern)) continue
            val p = rule.pattern.trim()
            if (p.isEmpty()) { bad += rule; continue }
            when (rule.mode) {
                KeywordMode.SUBSTRING -> ok += rule to { t: String -> t.contains(p, ignoreCase = true) }
                KeywordMode.WORD -> {
                    val r = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(p) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                    ok += rule to { t: String -> r.containsMatchIn(t) }
                }
                KeywordMode.REGEX -> {
                    val r = compileOrNull(p)
                    if (r == null) bad += rule else ok += rule to { t: String -> r.containsMatchIn(t) }
                }
            }
        }
        compiled = ok
        invalidRules = bad
    }

    val size: Int get() = compiled.size

    /** First rule matching [text] (raw and URL-decoded forms are both checked). */
    fun firstMatch(text: String): KeywordRule? {
        if (compiled.isEmpty() || text.isBlank()) return null
        val raw = text.take(MAX_INPUT).let { t -> allowedRegex?.replace(t, " ") ?: t }
        val decoded = decode(raw)
        // URLs and slugs join words with - _ + ; treat those as spaces so "lana-rhoades" matches "lana rhoades".
        val spaced = SEPARATORS.replace(decoded, " ").let { t -> allowedRegex?.replace(t, " ") ?: t }
        for ((rule, test) in compiled) {
            val hit = try {
                test(raw) || (decoded != raw && test(decoded)) || (spaced != decoded && test(spaced))
            } catch (_: Throwable) {
                false // StackOverflowError from pathological regexes etc.
            }
            if (hit) return rule
        }
        return null
    }

    companion object {
        const val MAX_INPUT = 2048
        private val SEPARATORS = Regex("[-_+]+")

        fun compileOrNull(pattern: String): Regex? = try {
            Regex(pattern, RegexOption.IGNORE_CASE)
        } catch (_: Exception) {
            null
        }

        /** Human-readable error for an invalid regex, or null when it is valid. */
        fun regexError(pattern: String): String? = when {
            pattern.isBlank() -> "Pattern is empty"
            else -> try {
                Regex(pattern); null
            } catch (e: Exception) {
                e.message?.lineSequence()?.firstOrNull() ?: "Invalid regular expression"
            }
        }

        private fun decode(s: String): String = try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }
}
