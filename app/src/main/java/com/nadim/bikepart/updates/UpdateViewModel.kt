package com.nadim.bikepart.updates

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Survives screen navigation and configuration changes. */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    val updater: AppUpdater,
    val reminders: UpdateReminders,
    val installer: AppInstaller,
) : ViewModel() {
    override fun onCleared() {
        updater.close()
    }
}
