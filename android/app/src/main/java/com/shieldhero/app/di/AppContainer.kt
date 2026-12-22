package com.shieldhero.app.di

import android.content.Context
import com.shieldhero.app.data.backup.BackupManager
import com.shieldhero.app.data.db.AppDatabase
import com.shieldhero.app.data.db.StreakEntity
import com.shieldhero.app.data.prefs.SettingsRepository
import com.shieldhero.app.data.security.PinStore
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.engine.BlockingEngine
import com.shieldhero.app.engine.ProtectionGuard
import com.shieldhero.app.services.CloneDetector
import com.shieldhero.app.services.InstalledAppsRepository
import com.shieldhero.app.services.UsageTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Manual dependency container. One per process for the app; tests create their own with an
 * in-memory database and separate preference files.
 */
class AppContainer(
    context: Context,
    dbName: String? = "shieldhero.db",
    prefsFile: String = SettingsRepository.DEFAULT_FILE,
    secureFile: String = "shield_secure",
) {
    val appContext: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db: AppDatabase = AppDatabase.build(appContext, dbName)
    val settings: SettingsRepository = SettingsRepository.create(appContext, CoroutineScope(scope.coroutineContext + Dispatchers.IO), prefsFile)
    val pinStore: PinStore by lazy { PinStore(appContext, secureFile) }
    val psl: PublicSuffixList by lazy { appContext.assets.open(PublicSuffixList.ASSET_NAME).use { PublicSuffixList.parse(it) } }

    /** Shared block/white lists from github.com/dekuotaku123/ShieldHero (lists folder). */
    val sharedLists = com.shieldhero.app.services.lists.SharedListsRepository(appContext, scope) { psl }
    val engine = BlockingEngine(scope, settings, db, { psl }, sharedLists.snapshot)
    val guard = ProtectionGuard(settings, engine, { pinStore }, db.partnerDao())
    val backup = BackupManager(db, settings)
    val installedApps = InstalledAppsRepository(appContext)
    val clones = CloneDetector(appContext, installedApps)
    val usage = UsageTracker(appContext)

    /** True while the app-lock screen should be shown (only relevant when app lock is enabled). */
    val appLocked = MutableStateFlow(true)

    init {
        scope.launch(Dispatchers.IO) {
            if (db.streakDao().getCurrent() == null) db.streakDao().insert(StreakEntity(startedAt = System.currentTimeMillis()))
        }
    }
}
