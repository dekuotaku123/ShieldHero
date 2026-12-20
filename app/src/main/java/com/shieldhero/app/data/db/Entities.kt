package com.shieldhero.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.GLOBAL_PROFILE_ID
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.Profile
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.domain.model.WeeklySchedule

@Entity(
    tableName = "rules",
    indices = [Index(value = ["type", "value", "profileId"], unique = true), Index("profileId")],
)
data class RuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: RuleType,
    val value: String,
    val keywordMode: KeywordMode = KeywordMode.SUBSTRING,
    val profileId: Long = GLOBAL_PROFILE_ID,
    val quotaMinutes: Int = 0,
    val enabled: Boolean = true,
    val label: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toDomain() = Rule(id, type, value, keywordMode, profileId, quotaMinutes, enabled, label)
}

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val colorIndex: Int = 0,
    val strict: Boolean = false,
    val manualActive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toDomain() = Profile(id, name, colorIndex, strict, manualActive)
}

@Entity(
    tableName = "schedules",
    foreignKeys = [ForeignKey(ProfileEntity::class, ["id"], ["profileId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("profileId")],
)
data class ScheduleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val label: String = "",
    val startMinute: Int,
    val endMinute: Int,
    val daysMask: Int,
    val enabled: Boolean = true,
) {
    fun toDomain() = WeeklySchedule(id, profileId, startMinute, endMinute, daysMask, enabled, label)
}

@Entity(tableName = "block_events", indices = [Index("timestamp")])
data class BlockEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val kind: BlockKind,
    val target: String,
    val detail: String = "",
    val profileName: String? = null,
)

@Entity(tableName = "streaks")
data class StreakEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
)

@Entity(tableName = "journal")
data class JournalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    /** 1 (awful) .. 5 (great). */
    val mood: Int,
    val trigger: String = "",
    val note: String = "",
    val relapse: Boolean = false,
)

@Entity(tableName = "partners")
data class PartnerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val email: String,
    val salt: String,
    val codeHash: String,
    val createdAt: Long = System.currentTimeMillis(),
    val rotatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "focus_sessions", indices = [Index("startedAt")])
data class FocusSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long,
    val plannedMinutes: Int,
    val focusedMinutes: Int,
    val completed: Boolean,
    val profileId: Long? = null,
)

data class TargetCount(val target: String, val kind: BlockKind, val count: Int)
