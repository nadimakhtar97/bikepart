package com.nadim.bikepart.ui.onboarding

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class OnboardingProfile(
    val completed: Boolean = false,
    val offlineMode: Boolean = false,
    val name: String = "",
    val phone: String = "",
    val email: String = "",
    val googleUid: String? = null,
) {
    val isConfigured: Boolean get() = completed && (offlineMode || googleUid != null || name.isNotBlank())
}

@Singleton
class OnboardingStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<OnboardingProfile> = _state.asStateFlow()

    fun current(): OnboardingProfile = _state.value

    fun updateProfile(
        name: String,
        phone: String,
        email: String,
        googleUid: String? = null,
        offlineMode: Boolean = false,
        completed: Boolean = true,
    ) {
        prefs.edit {
            putBoolean(KEY_COMPLETED, completed)
            putBoolean(KEY_OFFLINE_MODE, offlineMode)
            putString(KEY_NAME, name.trim())
            putString(KEY_PHONE, phone.trim())
            putString(KEY_EMAIL, email.trim())
            if (googleUid != null) putString(KEY_GOOGLE_UID, googleUid) else remove(KEY_GOOGLE_UID)
        }
        _state.value = read()
    }

    fun setOfflineMode(name: String, phone: String, email: String) {
        updateProfile(name = name, phone = phone, email = email, googleUid = null, offlineMode = true, completed = true)
    }

    fun clear() {
        prefs.edit { clear() }
        _state.value = OnboardingProfile()
    }

    private fun read(): OnboardingProfile {
        return OnboardingProfile(
            completed = prefs.getBoolean(KEY_COMPLETED, false),
            offlineMode = prefs.getBoolean(KEY_OFFLINE_MODE, false),
            name = prefs.getString(KEY_NAME, "") ?: "",
            phone = prefs.getString(KEY_PHONE, "") ?: "",
            email = prefs.getString(KEY_EMAIL, "") ?: "",
            googleUid = prefs.getString(KEY_GOOGLE_UID, null),
        )
    }

    companion object {
        private const val PREFS_NAME = "bikepart_onboarding"
        private const val KEY_COMPLETED = "completed"
        private const val KEY_OFFLINE_MODE = "offline_mode"
        private const val KEY_NAME = "name"
        private const val KEY_PHONE = "phone"
        private const val KEY_EMAIL = "email"
        private const val KEY_GOOGLE_UID = "google_uid"
    }
}
