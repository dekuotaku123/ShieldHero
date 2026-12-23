package com.shieldhero.app.domain

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.random.Random

/**
 * Snapshot of everything that decides whether ONE protected change is allowed right now
 * (requests are per change, see [UnlockRequests.state]).
 */
data class ProtectionState(
    /** Protection is switched on (a pause still counts as on). */
    val protectionOn: Boolean,
    /** End of the current Strict Mode lock; 0 when Strict Mode is off. */
    val strictUntil: Long,
    /** When the typed request for this change started its one-day cooldown; 0 when there is none. */
    val unlockRequestedAt: Long,
    /** End of the short window after this change's request was used; 0 when none is open. */
    val unlockedUntil: Long,
)

sealed interface UnlockDecision {
    data object Allowed : UnlockDecision
    /** Type the lines to start the one-day cooldown. */
    data object ChallengeRequired : UnlockDecision
    data class CooldownRunning(val remainingMs: Long) : UnlockDecision
    /** Strict Mode: nothing can be weakened, and nothing gets around it, until [until]. */
    data class LockedUntil(val until: Long) : UnlockDecision
}

/**
 * Fixed rules, not settings (settings could simply be switched to "instant"):
 *  - Normal mode: weakening anything needs [CHALLENGE_LINES] typed lines, then a [COOLDOWN_MS] wait.
 *  - Strict Mode: a [STRICT_LOCK_MS] lock. No unlock, partner code, pause or cooldown gets around it.
 */
object StrictModePolicy {
    /** After a request is used, the same change stays allowed for this long. */
    const val UNLOCK_WINDOW_MS = 5 * 60_000L
    /** Normal mode: wait this long after typing the lines. */
    const val COOLDOWN_MS = 24 * 3_600_000L
    /** A finished cooldown must be used within this window or it has to be requested again. */
    const val COOLDOWN_GRACE_MS = 24 * 3_600_000L
    /** Strict Mode lasts exactly this long from when it is switched on. */
    const val STRICT_LOCK_MS = 48 * 3_600_000L
    /** No lock may ever run longer than this (guards against a clock set far ahead, then back). */
    const val MAX_LOCK_MS = STRICT_LOCK_MS

    /** Caps a lock end time to at most [MAX_LOCK_MS] from [now]. */
    fun clampLockUntil(target: Long, now: Long): Long = minOf(target, now + MAX_LOCK_MS)

    /**
     * End of the Strict Mode lock for settings saved by a version before the two-day lock existed.
     * A lock that already had an end date keeps it; one without starts its two days now.
     * Null when Strict Mode was off (nothing to carry over).
     */
    fun migratedStrictUntil(strictEnabled: Boolean, oldLockUntil: Long, now: Long): Long? = when {
        !strictEnabled -> null
        oldLockUntil > now -> clampLockUntil(oldLockUntil, now)
        else -> now + STRICT_LOCK_MS
    }

    /** Kept for stored settings and backups from older versions; partners no longer unlock anything. */
    const val MAX_PARTNER_EMERGENCY_MIN = 48 * 60
    fun clampPartnerEmergencyMinutes(minutes: Int): Int = minutes.coerceIn(60, MAX_PARTNER_EMERGENCY_MIN)
    fun clampCooldownMinutes(minutes: Int): Int = minutes.coerceIn(1, 24 * 60)

    fun evaluate(s: ProtectionState, now: Long): UnlockDecision {
        if (now < s.strictUntil) return UnlockDecision.LockedUntil(s.strictUntil)
        if (!s.protectionOn) return UnlockDecision.Allowed // nothing to protect
        if (now < s.unlockedUntil) return UnlockDecision.Allowed
        if (s.unlockRequestedAt <= 0) return UnlockDecision.ChallengeRequired
        val readyAt = s.unlockRequestedAt + COOLDOWN_MS
        return when {
            now < readyAt -> UnlockDecision.CooldownRunning(readyAt - now)
            now <= readyAt + COOLDOWN_GRACE_MS -> UnlockDecision.Allowed
            else -> UnlockDecision.ChallengeRequired // expired, request again
        }
    }

    // ---- Typing challenge -------------------------------------------------------------------

    private val SENTENCES = listOf(
        "I am choosing to turn off my protection even though I set it up for a reason.",
        "My future self will thank me for staying focused right now.",
        "This urge is temporary and it will pass if I wait a few minutes.",
        "I understand that disabling blocking makes it easier to fall back into old habits.",
        "Every streak I protect makes the next one a little easier.",
        "I promised myself that I would only use my phone with intention.",
        "Discomfort now is the price of the person I want to become.",
        "I will take a deep breath and ask whether this is really what I want.",
        "The person I want to be does not need this right now.",
        "I can feel the urge without acting on it.",
        "Turning off protection is a choice I am making on purpose, not by reflex.",
        "I will remember how I felt the last time I gave in.",
        "Nothing on the other side of this screen will make my life better tonight.",
        "I set these rules when I was thinking clearly, and I trust that version of me.",
        "Waiting one more day costs me nothing, but giving in could cost me weeks of progress.",
        "If I still want this tomorrow, I can come back and decide calmly.",
        "The feeling I am chasing never lasts, and the regret always does.",
        "I am stronger than a craving that will be gone in a few minutes.",
        "Real rest and real connection will help me more than anything I could find here.",
        "I would rather be proud of myself tomorrow morning than comfortable for a moment now.",
        "Every time I wait, my brain learns that I am in control and not my impulses.",
        "I can go for a walk, drink some water or call a friend instead of this.",
        "Boredom and stress are signals to look after myself, not reasons to undo my protection.",
        "I deserve a mind that is calm, clear and free from this habit.",
        "Breaking a streak does not erase my progress, but protecting it builds my confidence.",
        "I am writing these words slowly so that I have time to change my mind.",
        "The people who care about me would want me to keep this protection in place.",
        "Small choices like this one decide who I become over the next year.",
        "I know exactly why I installed this app, and that reason has not gone away.",
        "Typing all of this is meant to be tiring, because the decision should not be easy.",
        "If I stop now and close this window, I lose nothing and keep everything I have built.",
        "I am allowed to feel restless without giving in to what that feeling asks for.",
        "Tomorrow I will be glad that I took the time to think before acting.",
        "My time and attention are valuable, and I choose to spend them on things that matter.",
        "Urges rise and fall like waves, and I can let this one pass without following it.",
        "I am the one who decides how I use this device, not a passing impulse.",
    )

    /** The unlock text is random sentences adding up to at least this many words. */
    const val CHALLENGE_MIN_WORDS = 200

    /** Longest single insertion the challenge box accepts: enough for a swiped word, too little for a paste. */
    const val MAX_CHALLENGE_INSERT = 20

    fun wordCount(text: String): Int = text.split(Regex("\\s+")).count { it.isNotBlank() }

    /** Random built-in sentences, one per line, until there are at least [minWords] words. */
    fun generateChallenge(minWords: Int = CHALLENGE_MIN_WORDS, random: Random = Random.Default): String {
        val out = ArrayList<String>()
        var words = 0
        while (words < minWords) {
            for (sentence in SENTENCES.shuffled(random)) {
                out += sentence
                words += wordCount(sentence)
                if (words >= minWords) break
            }
        }
        return out.joinToString("\n")
    }

    /**
     * What the challenge box keeps after an edit: a change that adds more than [MAX_CHALLENGE_INSERT]
     * characters at once is a paste (menu, keyboard clipboard or Ctrl+V), so it is refused.
     */
    fun acceptChallengeEdit(old: String, new: String): String = if (new.length - old.length > MAX_CHALLENGE_INSERT) old else new

    /** Number of whole words at the start of [typed] that match [expected] (where the typist is up to). */
    fun matchedWords(expected: String, typed: String): Int {
        val e = expected.trim().split(Regex("\\s+"))
        val t = typed.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val complete = if (typed.isNotEmpty() && !typed.last().isWhitespace()) t.dropLast(1) else t
        var n = 0
        while (n < complete.size && n < e.size && complete[n] == e[n]) n++
        return n
    }

    /** Start and end character offsets of every word in [text]. */
    fun wordRanges(text: String): List<IntRange> = Regex("\\S+").findAll(text).map { it.range }.toList()

    /** How many words at the start of [typed] match [expected]; -1 if [typed] already contains a mistake. */
    fun correctWordsSoFar(expected: String, typed: String): Int {
        val e = expected.trim().split(Regex("\\s+"))
        val t = typed.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        for ((i, w) in t.withIndex()) {
            if (i >= e.size) return -1
            val last = i == t.size - 1 && !typed.endsWith(" ") && !typed.endsWith("\n")
            if (if (last) !e[i].startsWith(w) else e[i] != w) return -1
        }
        return t.size
    }

    /** Exact match, but whitespace runs are collapsed so line-wrapping cannot cause failures. */
    fun isChallengeSatisfied(expected: String, typed: String): Boolean {
        fun norm(s: String) = s.trim().replace(Regex("\\s+"), " ")
        val e = norm(expected)
        return e.isNotEmpty() && e == norm(typed)
    }
}

/** Partner approval codes. Only a salted SHA-256 hash is stored, never the code. */
object PartnerCodes {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O/1/I

    fun generate(random: SecureRandom = SecureRandom()): String {
        val chars = (1..8).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        return chars.substring(0, 4) + "-" + chars.substring(4)
    }

    fun newSalt(random: SecureRandom = SecureRandom()): String =
        Base64.getEncoder().encodeToString(ByteArray(16).also { random.nextBytes(it) })

    fun normalize(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }

    fun hash(code: String, salt: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(Base64.getDecoder().decode(salt))
        md.update(normalize(code).toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun verify(code: String, salt: String, expectedHash: String): Boolean {
        if (normalize(code).length != 8) return false
        return MessageDigest.isEqual(
            hash(code, salt).toByteArray(Charsets.US_ASCII),
            expectedHash.toByteArray(Charsets.US_ASCII),
        )
    }
}
