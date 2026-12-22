package com.shieldhero.app.data.backup

import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.domain.model.ThemeMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class BackupFile(
    val format: String = FORMAT,
    val version: Int = CURRENT_VERSION,
    val createdAt: Long,
    val rules: List<BackupRule> = emptyList(),
    val profiles: List<BackupProfile> = emptyList(),
    val schedules: List<BackupSchedule> = emptyList(),
    val settings: BackupSettings = BackupSettings(),
) {
    companion object {
        const val FORMAT = "shieldhero-backup"
        const val CURRENT_VERSION = 1
    }
}

@Serializable
data class BackupRule(
    val type: String,
    val value: String,
    val keywordMode: String = KeywordMode.SUBSTRING.name,
    /** Matches [BackupProfile.key]; 0 = always-on rules. */
    val profileKey: Long = 0,
    val quotaMinutes: Int = 0,
    val enabled: Boolean = true,
    val label: String? = null,
)

@Serializable
data class BackupProfile(
    val key: Long,
    val name: String,
    val colorIndex: Int = 0,
    val strict: Boolean = false,
    val manualActive: Boolean = false,
)

@Serializable
data class BackupSchedule(
    val profileKey: Long,
    val label: String = "",
    val startMinute: Int,
    val endMinute: Int,
    val daysMask: Int,
    val enabled: Boolean = true,
)

@Serializable
data class BackupSettings(
    val customMessage: String = "",
    val enabledCategories: List<String> = emptyList(),
    val enabledFeeds: List<String> = emptyList(),
    val safeSearch: Boolean = false,
    val contentScan: Boolean = true,
    val contentSensitivity: String = "BALANCED",
    val blockUnsupportedBrowsers: Boolean = true,
    val redditNsfwGuard: Boolean = true,
    val safeApps: List<String> = emptyList(),
    val messagesFreeLimits: List<String> = emptyList(),
    val themeMode: String = ThemeMode.SYSTEM.name,
    val dynamicColor: Boolean = false,
    val accent: String = AccentPreset.SUNNY.name,
    val customChallenge: String = "",
)

class BackupFormatException(message: String) : Exception(message)

object BackupSerializer {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(backup: BackupFile): String = json.encodeToString(BackupFile.serializer(), backup)

    /** Parses and validates a backup; never throws, returns a failure with a readable message instead. */
    fun decode(text: String): Result<BackupFile> = runCatching {
        if (text.isBlank()) throw BackupFormatException("The file is empty")
        val file = try {
            json.decodeFromString(BackupFile.serializer(), text)
        } catch (e: Exception) {
            throw BackupFormatException("Not a valid ShieldHero backup (${e.message?.lineSequence()?.firstOrNull()})")
        }
        validate(file)
        file
    }

    private fun validate(f: BackupFile) {
        if (f.format != BackupFile.FORMAT) throw BackupFormatException("Unknown backup format '${f.format}'")
        if (f.version !in 1..BackupFile.CURRENT_VERSION) throw BackupFormatException("Unsupported backup version ${f.version}")
        val keys = f.profiles.map { it.key }.toSet()
        if (keys.size != f.profiles.size) throw BackupFormatException("Duplicate profile keys")
        if (0L in keys) throw BackupFormatException("Profile key 0 is reserved")
        f.profiles.forEach { if (it.name.isBlank()) throw BackupFormatException("A profile has no name") }
        f.rules.forEach { r ->
            if (RuleType.entries.none { it.name == r.type }) throw BackupFormatException("Unknown rule type '${r.type}'")
            if (KeywordMode.entries.none { it.name == r.keywordMode }) throw BackupFormatException("Unknown keyword mode '${r.keywordMode}'")
            if (r.value.isBlank()) throw BackupFormatException("A rule has an empty value")
            if (r.quotaMinutes !in 0..1440) throw BackupFormatException("Invalid quota ${r.quotaMinutes}")
            if (r.profileKey != 0L && r.profileKey !in keys) throw BackupFormatException("Rule refers to a missing profile")
        }
        f.schedules.forEach { s ->
            if (s.profileKey !in keys) throw BackupFormatException("Schedule refers to a missing profile")
            if (s.startMinute !in 0..1439 || s.endMinute !in 0..1439) throw BackupFormatException("Invalid schedule time")
            if (s.daysMask !in 0..0b1111111) throw BackupFormatException("Invalid schedule days")
        }
    }
}
