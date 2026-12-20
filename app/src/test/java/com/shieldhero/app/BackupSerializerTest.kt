package com.shieldhero.app

import com.shieldhero.app.data.backup.BackupFile
import com.shieldhero.app.data.backup.BackupProfile
import com.shieldhero.app.data.backup.BackupRule
import com.shieldhero.app.data.backup.BackupSchedule
import com.shieldhero.app.data.backup.BackupSerializer
import com.shieldhero.app.data.backup.BackupSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSerializerTest {
    private val sample = BackupFile(
        createdAt = 1_700_000_000_000,
        rules = listOf(
            BackupRule("DOMAIN", "reddit.com"),
            BackupRule("KEYWORD", "bet(ting)?", keywordMode = "REGEX", profileKey = 7),
            BackupRule("APP", "com.instagram.android", profileKey = 7, quotaMinutes = 30, label = "Instagram"),
            BackupRule("ALLOW_DOMAIN", "docs.google.com", enabled = false),
        ),
        profiles = listOf(BackupProfile(7, "GATE Study", 2, strict = true)),
        schedules = listOf(BackupSchedule(7, "Night", 22 * 60, 6 * 60, 0b1111111)),
        settings = BackupSettings(customMessage = "Breathe", enabledCategories = listOf("adult", "social"), enabledFeeds = listOf("yt_shorts"), safeSearch = true),
    )

    @Test fun roundTrip() {
        val json = BackupSerializer.encode(sample)
        assertTrue(json.contains("\"format\": \"shieldhero-backup\""))
        val back = BackupSerializer.decode(json).getOrThrow()
        assertEquals(sample, back)
    }

    @Test fun ignoresUnknownFields() {
        val json = BackupSerializer.encode(sample).replaceFirst("{", "{\"futureField\": 123,")
        assertEquals(sample, BackupSerializer.decode(json).getOrThrow())
    }

    @Test fun rejectsMalformedInput() {
        val bad = listOf(
            "",
            "not json",
            "{}",
            "[1,2,3]",
            """{"format":"something-else","version":1,"createdAt":1}""",
            """{"format":"shieldhero-backup","version":99,"createdAt":1}""",
            BackupSerializer.encode(sample.copy(rules = listOf(BackupRule("NOPE", "x")))),
            BackupSerializer.encode(sample.copy(rules = listOf(BackupRule("DOMAIN", "  ")))),
            BackupSerializer.encode(sample.copy(rules = listOf(BackupRule("DOMAIN", "a.com", profileKey = 99)))),
            BackupSerializer.encode(sample.copy(schedules = listOf(BackupSchedule(7, "", 2000, 0, 1)))),
            BackupSerializer.encode(sample.copy(schedules = listOf(BackupSchedule(42, "", 0, 60, 1)))),
            BackupSerializer.encode(sample.copy(profiles = listOf(BackupProfile(0, "Reserved")))),
            BackupSerializer.encode(sample.copy(rules = listOf(BackupRule("APP", "a.b", quotaMinutes = -5)))),
        )
        bad.forEachIndexed { i, text ->
            val r = BackupSerializer.decode(text)
            assertTrue("case $i should fail: $text", r.isFailure)
            assertTrue(r.exceptionOrNull()!!.message!!.isNotBlank())
        }
    }
}
