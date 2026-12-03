package com.nadim.bikepart

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.nadim.bikepart.updates.AppInstaller
import com.nadim.bikepart.updates.AppUpdater
import com.nadim.bikepart.updates.InstalledApp
import com.nadim.bikepart.updates.ReminderStorage
import com.nadim.bikepart.updates.UpdateReminders
import com.nadim.bikepart.updates.UpdateState
import com.nadim.bikepart.updates.UpdateViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class UpdateViewModelTest {
    @Test
    fun usesInjectedUpdaterAndClosesItWhenCleared() {
        val app = InstalledApp("com.nadim.bikepart", 1, "1.0", 33)
        var closeCount = 0
        val fake = object : AppUpdater {
            override val installed = app
            override val state = MutableStateFlow<UpdateState>(UpdateState.Idle)

            override suspend fun check() = Unit

            override fun close() {
                closeCount++
            }
        }
        val reminders = UpdateReminders(object : ReminderStorage {
            override fun getString(key: String): String? = null
            override fun putString(key: String, value: String) = Unit
        })
        val store = ViewModelStore()
        val factory = viewModelFactory {
            initializer { UpdateViewModel(fake, reminders, AppInstaller(app) { null }) }
        }

        val model = ViewModelProvider.create(store, factory)[UpdateViewModel::class]

        assertSame(fake, model.updater)
        assertEquals(0, closeCount)
        store.clear()
        assertEquals(1, closeCount)
    }
}
