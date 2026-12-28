package com.nadim.bikepart.sync

import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.common.api.Scope

internal fun managedPhotoAuthorizationRequest(attempt: ManagedPhotoEnrollment, reconnect: Boolean): AuthorizationRequest =
    AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope("openid"), Scope("https://www.googleapis.com/auth/drive.file")))
        .setOptOutIncludingGrantedScopes(true)
        .requestOfflineAccess(attempt.serverClientId, reconnect)
        .build()

internal enum class ManagedConsentOutcome { Connected, Cancelled, SessionChanged }

/** Called only from an explicit Admin button click. No auth code/token is
 * returned to the screen and no retry opens a consent dialog automatically. */
internal suspend fun connectManagedStorage(client: ManagedPhotoClient, account: ManagedPhotoAccount?, current: () -> Boolean,
    requestCode: suspend (ManagedPhotoEnrollment, Boolean) -> String?): ManagedConsentOutcome {
    if (!current()) return ManagedConsentOutcome.SessionChanged
    val attempt = client.beginEnrollment(account?.accountKey)
    if (!current()) return ManagedConsentOutcome.SessionChanged
    val code = requestCode(attempt, account != null)
    if (!current()) return ManagedConsentOutcome.SessionChanged
    if (code.isNullOrBlank()) return ManagedConsentOutcome.Cancelled
    val connected = client.finishEnrollment(attempt.attemptId, code)
    if (!current()) return ManagedConsentOutcome.SessionChanged
    check(account == null || connected == account.accountKey) { "invalid-photo-result" }
    return ManagedConsentOutcome.Connected
}
