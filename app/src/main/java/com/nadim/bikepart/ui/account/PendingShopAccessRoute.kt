package com.nadim.bikepart.ui.account

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.ClearCredentialException
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.sync.*
import com.nadim.bikepart.ui.approval.ShopAccessApplicantContent
import com.nadim.bikepart.ui.approval.ShopAccessApplicantView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

/** The pending gate never obtains workspace or authority. It owns only the
 * applicant's current status and exact retained submission. An access change
 * disposes this scope and all stale content/callbacks immediately. */
@Composable
internal fun PendingShopAccessRoute(model: ShopViewModel) {
    val account by model.access.collectAsStateWithLifecycle()
    val user = model.auth.currentUser
    val pending = account.pendingMember
    val verified = account.status == ShopAccess.Status.Verified && account.membership == null &&
        pending != null && account.uid == pending.uid && pending.role == ShopRole.PendingApproval &&
        !pending.active && pending.permissions.isEmpty() && user != null && user.uid == pending.uid &&
        user.isEmailVerified && pending.email != null && pending.email == user.email
    val credentials = CredentialManager.create(LocalContext.current)
    key(account.uid, verified, pending) {
        val scope = rememberCoroutineScope()
        val modelBusy by model.approvalBusy.collectAsStateWithLifecycle()
        var localBusy by remember { mutableStateOf(false) }
        var signingOut by remember { mutableStateOf(false) }
        var view by remember { mutableStateOf(ShopAccessApplicantView(checked = false, failed = !verified)) }
        var refresh by remember { mutableIntStateOf(0) }
        LaunchedEffect(verified, refresh) {
            if (!verified) return@LaunchedEffect
            var retained: PendingShopAccessIntent? = null
            view = ShopAccessApplicantView(checked = false)
            try {
                retained = model.readPendingShopAccessIntent()
                val (record, unmatched) = model.readPendingShopAccessStatus()
                view = ShopAccessApplicantView(record = record, retained = unmatched)
                Timber.d("step=shop_access_request_status outcome=verified")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                view = ShopAccessApplicantView(retained = retained, checked = false, failed = true)
                Timber.w("step=shop_access_request_status outcome=failed reason=remote")
            }
        }
        fun submit(reason: String) {
            if (!verified || localBusy || modelBusy) return
            localBusy = true
            scope.launch {
                try {
                    val record = model.requestShopAccessApproval(reason)
                    view = ShopAccessApplicantView(record = record)
                    Timber.d("step=shop_access_request outcome=verified")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    val retained = try { model.readPendingShopAccessIntent() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    view = ShopAccessApplicantView(retained = retained, checked = false, failed = true)
                    Timber.w("step=shop_access_request outcome=failed reason=remote")
                } finally { localBusy = false }
            }
        }
        fun cancel(record: PendingShopAccessApprovalStatus) {
            if (!verified || localBusy || modelBusy || view.record != record || !view.checked || view.failed) return
            localBusy = true
            scope.launch {
                try {
                    val result = model.pendingShopAccessApproval(mutating = true, expectedUid = account.uid) {
                        it.cancel(record.requestId, record.revision)
                    }
                    view = ShopAccessApplicantView(record = result)
                    Timber.d("step=shop_access_cancel outcome=verified")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    view = ShopAccessApplicantView(checked = false, failed = true)
                    refresh++
                    Timber.w("step=shop_access_cancel outcome=failed reason=remote")
                } finally { localBusy = false }
            }
        }
        ShopAccessApplicantContent(if (verified) pending?.displayName.orEmpty().ifBlank { user?.displayName.orEmpty() } else "",
            view, localBusy || modelBusy || signingOut,
            onSubmit = ::submit,
            onRefresh = {
                if (!verified || view.record?.effectState == "COMPLETED") model.refreshAccess()
                else refresh++
            },
            onCancel = ::cancel,
            onSignOut = {
                if (!signingOut) {
                    signingOut = true
                    scope.launch {
                        try {
                            model.auth.signOut()
                            credentials.clearCredentialState(ClearCredentialStateRequest())
                        } catch (_: ClearCredentialException) {
                            view = ShopAccessApplicantView(checked = false, failed = true)
                        } finally { signingOut = false }
                    }
                }
            })
    }
}
