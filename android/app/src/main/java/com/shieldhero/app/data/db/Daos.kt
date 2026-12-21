package com.shieldhero.app.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.shieldhero.app.domain.model.RuleType
import kotlinx.coroutines.flow.Flow

@Dao
interface BlockRuleDao {
    @Query("SELECT * FROM rules ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules WHERE type = :type ORDER BY createdAt DESC")
    fun observeByType(type: RuleType): Flow<List<RuleEntity>>

    @Query("SELECT * FROM rules")
    suspend fun getAll(): List<RuleEntity>

    @Query("SELECT * FROM rules WHERE id = :id")
    suspend fun getById(id: Long): RuleEntity?

    /** Returns -1 when an identical rule already exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(rule: RuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rules: List<RuleEntity>): List<Long>

    @Update
    suspend fun update(rule: RuleEntity)

    @Delete
    suspend fun delete(rule: RuleEntity)

    @Query("DELETE FROM rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE rules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE rules SET quotaMinutes = :minutes WHERE id = :id")
    suspend fun setQuota(id: Long, minutes: Int)

    @Query("DELETE FROM rules WHERE type = :type AND value = :value AND profileId = :profileId")
    suspend fun deleteMatching(type: RuleType, value: String, profileId: Long)

    @Query("DELETE FROM rules WHERE profileId = :profileId")
    suspend fun deleteForProfile(profileId: Long)

    @Query("DELETE FROM rules")
    suspend fun deleteAll()
}

@Dao
interface BlockProfileDao {
    @Query("SELECT * FROM profiles ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY createdAt ASC")
    suspend fun getAll(): List<ProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun getById(id: Long): ProfileEntity?

    @Query("SELECT * FROM profiles WHERE id = :id")
    fun observeById(id: Long): Flow<ProfileEntity?>

    @Insert
    suspend fun insert(profile: ProfileEntity): Long

    @Update
    suspend fun update(profile: ProfileEntity)

    @Delete
    suspend fun delete(profile: ProfileEntity)

    @Query("UPDATE profiles SET manualActive = :active WHERE id = :id")
    suspend fun setManualActive(id: Long, active: Boolean)

    @Query("DELETE FROM profiles")
    suspend fun deleteAll()
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM schedules ORDER BY startMinute ASC")
    fun observeAll(): Flow<List<ScheduleEntity>>

    @Query("SELECT * FROM schedules WHERE profileId = :profileId ORDER BY startMinute ASC")
    fun observeForProfile(profileId: Long): Flow<List<ScheduleEntity>>

    @Query("SELECT * FROM schedules")
    suspend fun getAll(): List<ScheduleEntity>

    @Insert
    suspend fun insert(schedule: ScheduleEntity): Long

    @Update
    suspend fun update(schedule: ScheduleEntity)

    @Delete
    suspend fun delete(schedule: ScheduleEntity)

    @Query("UPDATE schedules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM schedules")
    suspend fun deleteAll()
}

@Dao
interface BlockEventDao {
    @Insert
    suspend fun insert(event: BlockEventEntity): Long

    @Query("SELECT * FROM block_events WHERE timestamp >= :since ORDER BY timestamp DESC")
    fun observeSince(since: Long): Flow<List<BlockEventEntity>>

    @Query("SELECT * FROM block_events WHERE timestamp >= :since ORDER BY timestamp DESC")
    suspend fun getSince(since: Long): List<BlockEventEntity>

    @Query("SELECT COUNT(*) FROM block_events WHERE timestamp >= :since")
    fun observeCountSince(since: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM block_events WHERE timestamp >= :since")
    suspend fun countSince(since: Long): Int

    @Query(
        "SELECT target, kind, COUNT(*) AS count FROM block_events WHERE timestamp >= :since " +
            "GROUP BY target, kind ORDER BY count DESC LIMIT :limit",
    )
    fun observeTopTargets(since: Long, limit: Int): Flow<List<TargetCount>>

    @Query("DELETE FROM block_events WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long): Int

    @Query("DELETE FROM block_events")
    suspend fun deleteAll()
}

@Dao
interface StreakDao {
    @Query("SELECT * FROM streaks ORDER BY startedAt ASC")
    fun observeAll(): Flow<List<StreakEntity>>

    @Query("SELECT * FROM streaks ORDER BY startedAt ASC")
    suspend fun getAll(): List<StreakEntity>

    @Query("SELECT * FROM streaks WHERE endedAt IS NULL ORDER BY startedAt DESC LIMIT 1")
    suspend fun getCurrent(): StreakEntity?

    @Insert
    suspend fun insert(streak: StreakEntity): Long

    @Update
    suspend fun update(streak: StreakEntity)

    @Query("UPDATE streaks SET endedAt = :endedAt WHERE endedAt IS NULL")
    suspend fun closeOpen(endedAt: Long)

    /** Ends the running streak and starts a new one atomically. */
    @Transaction
    suspend fun relapse(now: Long): Long {
        closeOpen(now)
        return insert(StreakEntity(startedAt = now))
    }

    @Query("DELETE FROM streaks")
    suspend fun deleteAll()
}

@Dao
interface JournalDao {
    @Query("SELECT * FROM journal ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<JournalEntity>>

    @Insert
    suspend fun insert(entry: JournalEntity): Long

    @Delete
    suspend fun delete(entry: JournalEntity)

    @Query("DELETE FROM journal")
    suspend fun deleteAll()
}

@Dao
interface PartnerDao {
    @Query("SELECT * FROM partners ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<PartnerEntity>>

    @Query("SELECT * FROM partners")
    suspend fun getAll(): List<PartnerEntity>

    @Insert
    suspend fun insert(partner: PartnerEntity): Long

    @Update
    suspend fun update(partner: PartnerEntity)

    @Delete
    suspend fun delete(partner: PartnerEntity)
}

@Dao
interface FocusSessionDao {
    @Insert
    suspend fun insert(session: FocusSessionEntity): Long

    @Query("SELECT * FROM focus_sessions WHERE startedAt >= :since ORDER BY startedAt DESC")
    fun observeSince(since: Long): Flow<List<FocusSessionEntity>>

    @Query("SELECT COALESCE(SUM(focusedMinutes), 0) FROM focus_sessions WHERE startedAt >= :since")
    suspend fun minutesSince(since: Long): Int
}
