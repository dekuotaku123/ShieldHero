package com.shieldhero.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shieldhero.app.data.db.AppDatabase
import com.shieldhero.app.data.db.BlockEventEntity
import com.shieldhero.app.data.db.FocusSessionEntity
import com.shieldhero.app.data.db.JournalEntity
import com.shieldhero.app.data.db.PartnerEntity
import com.shieldhero.app.data.db.ProfileEntity
import com.shieldhero.app.data.db.RuleEntity
import com.shieldhero.app.data.db.ScheduleEntity
import com.shieldhero.app.data.db.StreakEntity
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.RuleType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DaoTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = AppDatabase.build(InstrumentationRegistry.getInstrumentation().targetContext, null)
    }

    @After fun tearDown() = db.close()

    @Test fun blockRuleDaoCrud() = runTest {
        val dao = db.ruleDao()
        val id = dao.insert(RuleEntity(type = RuleType.DOMAIN, value = "reddit.com"))
        assertTrue(id > 0)
        assertEquals(-1L, dao.insert(RuleEntity(type = RuleType.DOMAIN, value = "reddit.com"))) // unique
        dao.insert(RuleEntity(type = RuleType.KEYWORD, value = "casino", keywordMode = KeywordMode.WORD))
        assertEquals(1, dao.observeByType(RuleType.KEYWORD).first().size)
        dao.setEnabled(id, false)
        assertFalse(dao.getById(id)!!.enabled)
        dao.setQuota(id, 45)
        assertEquals(45, dao.getById(id)!!.quotaMinutes)
        dao.delete(dao.getById(id)!!)
        assertNull(dao.getById(id))
        assertEquals(1, dao.getAll().size)
    }

    @Test fun profileDaoAndScheduleCascade() = runTest {
        val pid = db.profileDao().insert(ProfileEntity(name = "Deep Work"))
        db.profileDao().setManualActive(pid, true)
        assertTrue(db.profileDao().getById(pid)!!.manualActive)
        db.profileDao().update(db.profileDao().getById(pid)!!.copy(name = "GATE Study", strict = true))
        assertEquals("GATE Study", db.profileDao().observeAll().first().single().name)

        val sid = db.scheduleDao().insert(ScheduleEntity(profileId = pid, startMinute = 22 * 60, endMinute = 6 * 60, daysMask = 0b1111111))
        db.scheduleDao().setEnabled(sid, false)
        assertFalse(db.scheduleDao().getAll().single().enabled)
        db.scheduleDao().update(db.scheduleDao().getAll().single().copy(label = "Night"))
        assertEquals("Night", db.scheduleDao().observeForProfile(pid).first().single().label)

        db.ruleDao().insert(RuleEntity(type = RuleType.APP, value = "com.instagram.android", profileId = pid))
        db.ruleDao().deleteForProfile(pid)
        db.profileDao().delete(db.profileDao().getById(pid)!!)
        assertTrue(db.scheduleDao().getAll().isEmpty()) // cascaded
        assertTrue(db.ruleDao().getAll().isEmpty())
    }

    @Test fun blockEventDaoQueries() = runTest {
        val dao = db.eventDao()
        val now = System.currentTimeMillis()
        repeat(3) { dao.insert(BlockEventEntity(timestamp = now - it, kind = BlockKind.DOMAIN, target = "reddit.com")) }
        dao.insert(BlockEventEntity(timestamp = now, kind = BlockKind.APP, target = "Instagram"))
        dao.insert(BlockEventEntity(timestamp = now - 500L * 86_400_000, kind = BlockKind.APP, target = "Old"))
        assertEquals(4, dao.countSince(now - 60_000))
        val top = dao.observeTopTargets(now - 60_000, 5).first()
        assertEquals("reddit.com", top.first().target)
        assertEquals(3, top.first().count)
        assertEquals(1, dao.deleteOlderThan(now - 400L * 86_400_000))
        dao.deleteAll()
        assertEquals(0, dao.countSince(0))
    }

    @Test fun streakDaoRelapse() = runTest {
        val dao = db.streakDao()
        dao.insert(StreakEntity(startedAt = 1_000))
        assertNotNull(dao.getCurrent())
        dao.relapse(5_000)
        val all = dao.getAll()
        assertEquals(2, all.size)
        assertEquals(5_000L, all[0].endedAt)
        assertEquals(5_000L, dao.getCurrent()!!.startedAt)
    }

    @Test fun journalPartnerAndFocusDaos() = runTest {
        val jid = db.journalDao().insert(JournalEntity(timestamp = 1, mood = 2, trigger = "Stress", note = "late night", relapse = true))
        assertEquals("Stress", db.journalDao().observeAll().first().single().trigger)
        db.journalDao().delete(JournalEntity(id = jid, timestamp = 1, mood = 2))
        assertTrue(db.journalDao().observeAll().first().isEmpty())

        db.partnerDao().insert(PartnerEntity(name = "Asha", email = "a@example.com", salt = "c2FsdA==", codeHash = "h"))
        val p = db.partnerDao().getAll().single()
        db.partnerDao().update(p.copy(codeHash = "h2"))
        assertEquals("h2", db.partnerDao().getAll().single().codeHash)
        db.partnerDao().delete(p)
        assertTrue(db.partnerDao().getAll().isEmpty())

        val now = System.currentTimeMillis()
        db.focusDao().insert(FocusSessionEntity(startedAt = now, endedAt = now, plannedMinutes = 25, focusedMinutes = 25, completed = true))
        db.focusDao().insert(FocusSessionEntity(startedAt = now, endedAt = now, plannedMinutes = 50, focusedMinutes = 10, completed = false))
        assertEquals(35, db.focusDao().minutesSince(now - 1))
    }
}
