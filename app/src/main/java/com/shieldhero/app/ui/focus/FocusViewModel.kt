package com.shieldhero.app.ui.focus

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shieldhero.app.data.db.ProfileEntity
import com.shieldhero.app.data.db.ScheduleEntity
import com.shieldhero.app.di.AppContainer
import com.shieldhero.app.services.FocusSessionService
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FocusViewModel(private val c: AppContainer) : ViewModel() {
    val settings = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val profiles = c.db.profileDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val schedules = c.db.scheduleDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val rules = c.db.ruleDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun start(context: Context, minutes: Int, profileId: Long?) = FocusSessionService.start(context, minutes, profileId)
    fun pause(context: Context) = FocusSessionService.command(context, FocusSessionService.ACTION_PAUSE)
    fun resume(context: Context) = FocusSessionService.command(context, FocusSessionService.ACTION_RESUME)
    fun stop(context: Context) = FocusSessionService.command(context, FocusSessionService.ACTION_STOP)

    suspend fun createProfile(name: String): Long = c.db.profileDao().insert(ProfileEntity(name = name.trim(), colorIndex = profiles.value.size % 5))

    fun setManualActive(p: ProfileEntity, active: Boolean) = viewModelScope.launch { c.db.profileDao().setManualActive(p.id, active) }
    fun updateProfile(p: ProfileEntity) = viewModelScope.launch { c.db.profileDao().update(p) }
    fun deleteProfile(p: ProfileEntity) = viewModelScope.launch {
        c.db.ruleDao().deleteForProfile(p.id)
        c.db.profileDao().delete(p) // schedules cascade
    }

    fun saveSchedule(s: ScheduleEntity) = viewModelScope.launch {
        if (s.id == 0L) c.db.scheduleDao().insert(s) else c.db.scheduleDao().update(s)
    }
    fun setScheduleEnabled(s: ScheduleEntity, enabled: Boolean) = viewModelScope.launch { c.db.scheduleDao().setEnabled(s.id, enabled) }
    fun deleteSchedule(s: ScheduleEntity) = viewModelScope.launch { c.db.scheduleDao().delete(s) }
}
