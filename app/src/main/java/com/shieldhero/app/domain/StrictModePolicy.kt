package com.shieldhero.app.domain

import com.shieldhero.app.domain.model.UnlockMode
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.random.Random

/** Snapshot of everything that decides whether a protected change is allowed right now. */
data class ProtectionState(
    val strictActive: Boolean,
    val unlockMode: UnlockMode,
    val cooldownMs: Long,
    val commitmentUntil: Long,
    val unlockRequestedAt: Long,
    val unlockedUntil: Long,
    val partnerLock: Boolean,
    val partnerEmergencyMs: Long,
    val partnerRequestedAt: Long,
)

sealed interface UnlockDecision {
    data object Allowed : UnlockDecision
    data class CooldownRequired(val totalMs: Long) : UnlockDecision
    data class CooldownRunning(val remainingMs: Long) : UnlockDecision
    data class LockedUntil(val until: Long) : UnlockDecision
    data object ChallengeRequired : UnlockDecision
    data object PinRequired : UnlockDecision
    /** [emergencyRemainingMs] is null when no emergency cooldown has been started. */
    data class PartnerRequired(val emergencyMs: Long, val emergencyRemainingMs: Long?) : UnlockDecision
}

object StrictModePolicy {
    /** After a successful unlock, protected changes stay allowed for this long. */
    const val UNLOCK_WINDOW_MS = 5 * 60_000L
    /** A finished cooldown must be used within this window or it has to be requested again. */
    const val COOLDOWN_GRACE_MS = 15 * 60_000L
    const val MIN_COOLDOWN_MIN = 1
    const val MAX_COOLDOWN_MIN = 24 * 60

    fun clampCooldownMinutes(minutes: Int): Int = minutes.coerceIn(MIN_COOLDOWN_MIN, MAX_COOLDOWN_MIN)

    /** No Strict Mode lock (commitment or emergency cooldown) may run longer than two days. */
    const val MAX_LOCK_MS = 48 * 3_600_000L
    const val MAX_PARTNER_EMERGENCY_MIN = 48 * 60

    /** Caps a commitment end time to at most [MAX_LOCK_MS] from [now]. */
    fun clampLockUntil(target: Long, now: Long): Long = minOf(target, now + MAX_LOCK_MS)

    fun clampPartnerEmergencyMinutes(minutes: Int): Int = minutes.coerceIn(60, MAX_PARTNER_EMERGENCY_MIN)

    fun evaluate(s: ProtectionState, now: Long): UnlockDecision {
        if (!s.strictActive) return UnlockDecision.Allowed
        if (now < s.unlockedUntil) return UnlockDecision.Allowed

        // A commitment lock cannot be bypassed, even by a partner.
        if (s.unlockMode == UnlockMode.COMMITMENT && now < s.commitmentUntil) {
            return UnlockDecision.LockedUntil(s.commitmentUntil)
        }

        if (s.partnerLock) {
            if (s.partnerRequestedAt <= 0) return UnlockDecision.PartnerRequired(s.partnerEmergencyMs, null)
            val remaining = s.partnerRequestedAt + s.partnerEmergencyMs - now
            return if (remaining <= 0) UnlockDecision.Allowed
            else UnlockDecision.PartnerRequired(s.partnerEmergencyMs, remaining)
        }

        return when (s.unlockMode) {
            UnlockMode.INSTANT -> UnlockDecision.Allowed
            UnlockMode.COMMITMENT -> UnlockDecision.Allowed // deadline has passed
            UnlockMode.CHALLENGE -> UnlockDecision.ChallengeRequired
            UnlockMode.PIN -> UnlockDecision.PinRequired
            UnlockMode.COOLDOWN -> {
                if (s.unlockRequestedAt <= 0) return UnlockDecision.CooldownRequired(s.cooldownMs)
                val readyAt = s.unlockRequestedAt + s.cooldownMs
                when {
                    now < readyAt -> UnlockDecision.CooldownRunning(readyAt - now)
                    now <= readyAt + COOLDOWN_GRACE_MS -> UnlockDecision.Allowed
                    else -> UnlockDecision.CooldownRequired(s.cooldownMs) // expired, request again
                }
            }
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
    )

    /** The typing challenge is always 5-8 lines long. */
    const val MIN_CHALLENGE_LINES = 5
    const val MAX_CHALLENGE_LINES = 8
    const val DEFAULT_CHALLENGE_LINES = 6

    /**
     * One sentence per line, [MIN_CHALLENGE_LINES]..[MAX_CHALLENGE_LINES] lines. A custom text
     * shorter than the minimum is padded with built-in sentences so it is never trivially short.
     */
    fun generateChallenge(sentences: Int, custom: String?, random: Random = Random.Default): String {
        val count = sentences.coerceIn(MIN_CHALLENGE_LINES, MAX_CHALLENGE_LINES)
        val customLines = custom?.trim().orEmpty()
            .split(Regex("(?<=[.!?])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        if (customLines.size >= MIN_CHALLENGE_LINES) return customLines.joinToString("\n")
        val padding = SENTENCES.filter { it !in customLines }.shuffled(random).take(count - customLines.size)
        return (customLines + padding).joinToString("\n")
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
