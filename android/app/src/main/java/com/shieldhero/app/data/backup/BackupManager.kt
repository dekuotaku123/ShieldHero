package com.shieldhero.app.data.backup

import androidx.room.withTransaction
import com.shieldhero.app.data.db.AppDatabase
import com.shieldhero.app.data.db.ProfileEntity
import com.shieldhero.app.data.db.RuleEntity
import com.shieldhero.app.data.db.ScheduleEntity
import com.shieldhero.app.data.prefs.SettingsRepository
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.GLOBAL_PROFILE_ID
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.domain.model.ThemeMode

class BackupManager(private val db: AppDatabase, private val settings: SettingsRepository) {

    suspend fun export(now: Long = System.currentTimeMillis()): BackupFile {
        val s = settings.current()
        return BackupFile(
            createdAt = now,
            rules = db.ruleDao().getAll().map {
                BackupRule(it.type.name, it.value, it.keywordMode.name, it.profileId, it.quotaMinutes, it.enabled, it.label)
            },
            profiles = db.profileDao().getAll().map { BackupProfile(it.id, it.name, it.colorIndex, it.strict, it.manualActive) },
            schedules = db.scheduleDao().getAll().map {
                BackupSchedule(it.profileId, it.label, it.startMinute, it.endMinute, it.daysMask, it.enabled)
            },
            settings = BackupSettings(
                customMessage = s.customMessage,
                enabledCategories = s.enabledCategories.sorted(),
                enabledFeeds = s.enabledFeeds.sorted(),
                safeSearch = s.safeSearch,
                contentScan = s.contentScan,
                contentSensitivity = s.contentSensitivity.name,
                blockUnsupportedBrowsers = s.blockUnsupportedBrowsers,
                redditNsfwGuard = s.redditNsfwGuard,
                safeApps = com.shieldhero.app.domain.SafeApps.parse(s.safeApps).map { it.packageName },
                messagesFreeLimits = s.messagesFreeLimits.sorted(),
                themeMode = s.themeMode.name,
                dynamicColor = s.dynamicColor,
                accent = s.accent.name,
                customChallenge = s.customChallenge,
            ),
        )
    }

    suspend fun exportJson(): String = BackupSerializer.encode(export())

    /** Replaces rules, profiles and schedules with the backup's content. Returns a summary. */
    suspend fun import(file: BackupFile): String {
        db.withTransaction {
            db.ruleDao().deleteAll()
            db.scheduleDao().deleteAll()
            db.profileDao().deleteAll()
            val idMap = HashMap<Long, Long>()
            idMap[GLOBAL_PROFILE_ID] = GLOBAL_PROFILE_ID
            file.profiles.forEach { p ->
                idMap[p.key] = db.profileDao().insert(ProfileEntity(name = p.name, colorIndex = p.colorIndex, strict = p.strict, manualActive = p.manualActive))
            }
            db.ruleDao().insertAll(
                file.rules.map {
                    RuleEntity(
                        type = RuleType.valueOf(it.type),
                        value = it.value,
                        keywordMode = KeywordMode.valueOf(it.keywordMode),
                        profileId = idMap.getValue(it.profileKey),
                        quotaMinutes = it.quotaMinutes,
                        enabled = it.enabled,
                        label = it.label,
                    )
                },
            )
            file.schedules.forEach {
                db.scheduleDao().insert(
                    ScheduleEntity(profileId = idMap.getValue(it.profileKey), label = it.label, startMinute = it.startMinute, endMinute = it.endMinute, daysMask = it.daysMask, enabled = it.enabled),
                )
            }
        }
        val st = file.settings
        settings.setCustomMessage(st.customMessage)
        settings.setEnabledCategories(st.enabledCategories.toSet())
        settings.setEnabledFeeds(st.enabledFeeds.toSet())
        settings.setSafeSearch(st.safeSearch)
        settings.setContentScan(st.contentScan)
        settings.setBlockUnsupportedBrowsers(st.blockUnsupportedBrowsers)
        settings.setRedditNsfwGuard(st.redditNsfwGuard)
        settings.setSafeApps(com.shieldhero.app.domain.SafeApps.fromBackup(st.safeApps, System.currentTimeMillis()))
        settings.setMessagesFreeLimits(st.messagesFreeLimits.toSet())
        com.shieldhero.app.domain.model.ContentSensitivity.entries.firstOrNull { it.name == st.contentSensitivity }?.let { settings.setContentSensitivity(it) }
        ThemeMode.entries.firstOrNull { it.name == st.themeMode }?.let { settings.setThemeMode(it) }
        settings.setDynamicColor(st.dynamicColor)
        AccentPreset.entries.firstOrNull { it.name == st.accent }?.let { settings.setAccent(it) }
        settings.setCustomChallenge(st.customChallenge)
        return "Imported ${file.rules.size} rules, ${file.profiles.size} profiles and ${file.schedules.size} schedules"
    }
}
