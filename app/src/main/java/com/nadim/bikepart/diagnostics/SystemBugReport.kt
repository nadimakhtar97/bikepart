package com.nadim.bikepart.diagnostics

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.nadim.bikepart.sync.ShopRole
import kotlinx.coroutines.CancellationException
import timber.log.Timber

internal enum class SystemBugReportOutcome { SettingsOpened, SettingsUnavailable, CaptureFailed, SnapshotUnavailable, Denied }

/** A normal app may open system settings, but cannot capture or share Android's privileged report. */
internal fun openSystemBugReportSettings(
    role: ShopRole?, buildType: String, unlocked: Boolean, launch: ((Intent) -> Unit)?,
): Boolean {
    if (!diagnosticAllowed(role, buildType, unlocked)) return false
    if (launch == null) {
        Timber.w("step=system_bug_report outcome=failed reason=no_activity")
        return false
    }
    return try {
        launch(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        Timber.d("step=system_bug_report outcome=settings_opened")
        true
    } catch (_: ActivityNotFoundException) {
        Timber.w("step=system_bug_report outcome=failed reason=settings_unavailable")
        false
    } catch (_: SecurityException) {
        Timber.w("step=system_bug_report outcome=failed reason=settings_denied")
        false
    }
}

/** Freeze the redacted app snapshot before leaving the app, without sharing it automatically. */
internal suspend fun prepareSystemBugReport(
    authorized: () -> Boolean,
    capture: suspend () -> Uri,
    onCaptured: (Uri) -> Unit,
    openSettings: () -> Boolean,
): SystemBugReportOutcome {
    if (!authorized()) return SystemBugReportOutcome.Denied
    val uri = try {
        capture()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Timber.w("step=system_bug_report outcome=failed reason=capture_failed")
        return SystemBugReportOutcome.CaptureFailed
    }
    if (!authorized()) return SystemBugReportOutcome.Denied
    onCaptured(uri)
    return if (openSettings()) SystemBugReportOutcome.SettingsOpened else SystemBugReportOutcome.SettingsUnavailable
}
