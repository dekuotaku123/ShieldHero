package com.shieldhero.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.shieldhero.app.data.db.BlockEventEntity
import com.shieldhero.app.data.db.ProfileEntity
import com.shieldhero.app.data.db.ScheduleEntity
import com.shieldhero.app.data.prefs.SettingsRepository
import com.shieldhero.app.domain.model.AccentPreset
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.ThemeMode
import com.shieldhero.app.domain.model.UnlockMode
import com.shieldhero.app.services.workers.DailySummaryWorker
import com.shieldhero.app.services.workers.ScheduleWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SettingsAndWorkerTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun dataStorePersistsAcrossInstances() = runBlocking {
        val file = "test_prefs_${UUID.randomUUID()}"
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = SettingsRepository.create(context, scope1, file)
        assertEquals(UnlockMode.INSTANT, repo.current().unlockMode) // defaults
        repo.setStrictEnabled(true)
        repo.setUnlockMode(UnlockMode.COOLDOWN)
        repo.setCooldownMinutes(45)
        repo.setThemeMode(ThemeMode.AMOLED)
        repo.setAccent(AccentPreset.INDIGO)
        repo.setCategoryEnabled("gambling", true)
        repo.setFeedEnabled("yt_shorts", true)
        repo.startFocus(1, 2, 25, 7)
        scope1.coroutineContext[Job]!!.cancelAndJoin()

        // A fresh DataStore over the same file sees the persisted values.
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val s = SettingsRepository.create(context, scope2, file).current()
        assertTrue(s.strictEnabled)
        assertEquals(UnlockMode.COOLDOWN, s.unlockMode)
        assertEquals(45, s.cooldownMinutes)
        assertEquals(ThemeMode.AMOLED, s.themeMode)
        assertEquals(AccentPreset.INDIGO, s.accent)
        assertTrue("gambling" in s.enabledCategories && "adult" in s.enabledCategories)
        assertEquals(setOf("yt_shorts"), s.enabledFeeds)
        assertEquals(7L, s.focusProfileId)
        scope2.cancel()
    }

    @Test fun dailySummaryWorkerCountsEvents() = runBlocking {
        val c = context.container
        val before = c.db.eventDao().countSince(System.currentTimeMillis() - 86_400_000)
        c.db.eventDao().insert(BlockEventEntity(timestamp = System.currentTimeMillis(), kind = BlockKind.DOMAIN, target = "worker-test.com"))
        val worker = TestListenableWorkerBuilder<DailySummaryWorker>(context).build()
        val result = worker.doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(before + 1, (result as ListenableWorker.Result.Success).outputData.getInt(DailySummaryWorker.KEY_BLOCKED, -1))
        assertTrue(DailySummaryWorker.summaryText(1, 25).contains("1 attempt"))
    }

    @Test fun scheduleWorkerRecordsActiveProfiles() = runBlocking {
        val c = context.container
        val pid = c.db.profileDao().insert(ProfileEntity(name = "Worker test ${UUID.randomUUID()}"))
        // All-day, every-day schedule: always active.
        val sid = c.db.scheduleDao().insert(ScheduleEntity(profileId = pid, startMinute = 0, endMinute = 0, daysMask = 0b1111111))
        try {
            val result = TestListenableWorkerBuilder<ScheduleWorker>(context).build().doWork()
            assertTrue(result is ListenableWorker.Result.Success)
            assertTrue(pid.toString() in c.settings.current().lastScheduleProfiles)
        } finally {
            c.db.scheduleDao().getAll().firstOrNull { it.id == sid }?.let { c.db.scheduleDao().delete(it) }
            c.db.profileDao().getById(pid)?.let { c.db.profileDao().delete(it) }
        }
    }
}
