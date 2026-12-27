package com.shieldhero.app.domain.model

/** Kinds of user-defined rules. */
enum class RuleType {
    APP, DOMAIN, ALLOW_DOMAIN, KEYWORD, FEED_CUSTOM,
    /** Allowlisted word/phrase: never blocks, even when it is a built-in keyword. */
    ALLOW_KEYWORD,
}

/** How a keyword rule is matched against URLs / page text. */
enum class KeywordMode(val label: String) {
    SUBSTRING("Contains"),
    WORD("Whole word"),
    REGEX("Regex"),
}

/** What triggered a block. Logged into the BlockEvent table. */
enum class BlockKind(val label: String) {
    APP("App"),
    DOMAIN("Website"),
    KEYWORD("Keyword"),
    REEL("Short video"),
    SETTINGS_TAMPER("Settings guard"),
    DNS("DNS filter"),
    CONTENT("Page content"),
}

/** How eagerly page-text scanning flags a site as explicit. */
enum class ContentSensitivity(val label: String, val description: String) {
    RELAXED("Relaxed", "Only blocks pages that are overwhelmingly explicit."),
    BALANCED("Balanced", "Blocks clearly explicit pages; sex-ed and news usually pass."),
    STRICT("Strict", "Blocks on fewer explicit cues. May catch some borderline pages."),
}

/** How protection can be switched off while Strict Mode is active. */
enum class UnlockMode(val label: String, val description: String) {
    INSTANT("Instant off", "Changes apply immediately."),
    COOLDOWN("Cooldown delay", "Request a change, then wait out a countdown."),
    COMMITMENT("Timed commitment", "Locked until a date you choose. No way around it."),
    CHALLENGE("Typing challenge", "Retype an accountability text exactly."),
    PIN("PIN / biometric", "Unlock with your app PIN or fingerprint."),
}

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark"), AMOLED("AMOLED") }

enum class AccentPreset(val label: String, val seed: Long) {
    SUNNY("Sunny", 0xFFF9B921),
    EMERALD("Emerald", 0xFF10B981),
    INDIGO("Indigo", 0xFF6366F1),
    SKY("Sky", 0xFF0EA5E9),
    AMBER("Amber", 0xFFF59E0B),
    CORAL("Coral", 0xFFF43F5E),
    VIOLET("Violet", 0xFF7C5CFA),
}

/** Profile id used for rules that are always on (not tied to a profile). */
const val GLOBAL_PROFILE_ID = 0L

/** Plain rule model used by the domain layer. */
data class Rule(
    val id: Long,
    val type: RuleType,
    val value: String,
    val keywordMode: KeywordMode = KeywordMode.SUBSTRING,
    val profileId: Long = GLOBAL_PROFILE_ID,
    val quotaMinutes: Int = 0,
    val enabled: Boolean = true,
    val label: String? = null,
) {
    /** A site the page-text check blocked by itself, as opposed to one the user added. */
    val isAutoBlock: Boolean get() = type == RuleType.DOMAIN && label == AUTO_LABEL

    companion object { const val AUTO_LABEL = "Auto-detected: explicit page text" }
}

data class Profile(
    val id: Long,
    val name: String,
    val colorIndex: Int = 0,
    val strict: Boolean = false,
    val manualActive: Boolean = false,
)

data class WeeklySchedule(
    val id: Long,
    val profileId: Long,
    /** Minutes after midnight, 0..1439. */
    val startMinute: Int,
    val endMinute: Int,
    /** Bit 0 = Monday ... bit 6 = Sunday. */
    val daysMask: Int,
    val enabled: Boolean = true,
    val label: String = "",
)

/** A positive match produced by the blocking engine. */
data class BlockHit(
    val kind: BlockKind,
    val target: String,
    val detail: String = target,
    val profileName: String? = null,
)
