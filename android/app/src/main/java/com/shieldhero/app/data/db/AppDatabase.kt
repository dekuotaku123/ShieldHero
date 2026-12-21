package com.shieldhero.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        RuleEntity::class, ProfileEntity::class, ScheduleEntity::class, BlockEventEntity::class,
        StreakEntity::class, JournalEntity::class, PartnerEntity::class, FocusSessionEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun ruleDao(): BlockRuleDao
    abstract fun profileDao(): BlockProfileDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun eventDao(): BlockEventDao
    abstract fun streakDao(): StreakDao
    abstract fun journalDao(): JournalDao
    abstract fun partnerDao(): PartnerDao
    abstract fun focusDao(): FocusSessionDao

    companion object {
        fun build(context: Context, name: String?): AppDatabase {
            val builder = if (name == null) {
                Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            } else {
                Room.databaseBuilder(context, AppDatabase::class.java, name)
            }
            return builder.build()
        }
    }
}
