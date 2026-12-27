package com.nadim.bikepart.ui.settings

import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import com.nadim.bikepart.R
import com.nadim.bikepart.prbuilds.PR_BUILD_REPOSITORY
import com.nadim.bikepart.prbuilds.PrBuildDiscovery
import com.nadim.bikepart.prbuilds.PrBuildHttp
import com.nadim.bikepart.prbuilds.PrBuildInfo
import com.nadim.bikepart.prbuilds.PrSignedBuild
import com.nadim.bikepart.updates.AndroidAppInstaller
import com.nadim.bikepart.updates.AvailableUpdate
import com.nadim.bikepart.updates.DownloadState
import com.nadim.bikepart.updates.InstallResult
import com.nadim.bikepart.updates.InstalledApp
import com.nadim.bikepart.updates.PackageManagerApkInspector
import com.nadim.bikepart.updates.UpdateDownloads
import com.nadim.bikepart.updates.UpdateHttp
import com.nadim.bikepart.updates.signingDigests
import java.io.File
import com.nadim.bikepart.ui.components.ShopGroup
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopSectionHeader
import com.nadim.bikepart.ui.components.ShopTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

/** Debug-only UI: hands a verified run or fallback PR checks link to the browser. */
@Composable
internal fun PrTestBuilds(busy: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val discovery = remember { PrBuildDiscovery(PrBuildHttp()::get) }
    val installed = remember(context) {
        val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        InstalledApp(context.packageName, own.longVersionCode, own.versionName.orEmpty(), Build.VERSION.SDK_INT, signingDigests(own))
    }
    val http = remember { UpdateHttp() }
    val inspector = remember(context) { PackageManagerApkInspector(context) }
    val downloads = remember(context) {
        UpdateDownloads(File(context.filesDir, "app-updates/pr-tests"), installed, inspector, transfer = http::download)
    }
    val installer = remember(context) { AndroidAppInstaller(context, installed, inspector) }
    val download by downloads.state.collectAsState()
    DisposableEffect(downloads) { onDispose { downloads.close() } }
    var signed by remember { mutableStateOf<AvailableUpdate?>(null) }
    var installing by remember { mutableStateOf(false) }
    var installResult by remember { mutableStateOf<InstallResult?>(null) }
    suspend fun signedCandidate(info: PrBuildInfo): AvailableUpdate? {
        val url = PrSignedBuild.path(info) ?: return null
        val response = http.get("$url/pr-build.json")
        return if (response.status == 200) PrSignedBuild.candidate(info, installed, response.body) else null
    }
    var input by rememberSaveable { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<PrBuildInfo?>(null) }
    var failure by remember { mutableStateOf(false) }
    var browserFailure by remember { mutableStateOf(false) }
    val transferring = download is DownloadState.Downloading || download is DownloadState.Verifying
    val locked = busy || checking || transferring || installing
    val number = input.toIntOrNull()?.takeIf { it in 1..999_999_999 }

    fun open(url: String) {
        browserFailure = false
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            browserFailure = true
        }
    }

    ShopSectionHeader(stringResource(R.string.pr_test_builds))
    ShopGroup {
        Text(stringResource(R.string.pr_test_builds_intro))
        ShopTextField(input, {
            input = it.filter { c -> c in '0'..'9' }.take(9)
            result = null
            signed = null
            installResult = null
            failure = false
            browserFailure = false
        }, label = stringResource(R.string.pr_test_number), enabled = !locked,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        ShopPrimaryButton(stringResource(if (checking) R.string.pr_test_checking else R.string.pr_test_check),
            enabled = number != null && !locked, onClick = {
                val requested = number ?: return@ShopPrimaryButton
                checking = true
                result = null
                signed = null
                installResult = null
                failure = false
                scope.launch {
                    try {
                        val info = discovery.find(requested)
                        result = info
                        signed = try { signedCandidate(info) } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null }
                        downloads.reconcile(signed)
                        Timber.d("step=pr_build_check outcome=complete")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failure = true
                        Timber.w("step=pr_build_check outcome=failed reason=metadata_unavailable")
                    } finally {
                        checking = false
                    }
                }
            })
        val liveStatus = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        if (failure) Text(stringResource(R.string.pr_test_check_failed), modifier = liveStatus)
        result?.let { info ->
            Text(stringResource(R.string.pr_test_head, info.number, info.headSha))
            Text(stringResource(when {
                !info.eligible -> R.string.pr_test_not_eligible
                info.artifactAvailable -> R.string.pr_test_ready
                info.status == "completed" && info.conclusion != "success" -> R.string.pr_test_checks_failed
                info.status == "completed" -> R.string.pr_test_no_artifact
                info.status != null -> R.string.pr_test_pending
                else -> R.string.pr_test_no_current_run
            }), modifier = liveStatus)
            if (info.artifactAvailable && info.runUrl != null) {
                ShopPrimaryButton(stringResource(R.string.pr_test_open_download),
                    enabled = !busy && !checking, onClick = { open(info.runUrl) })
            }
        }
        signed?.let { available ->
            Text(available.summary)
            Text(stringResource(R.string.pr_test_signed_ready))
            val current = download.takeIf { it.release == available }
            when (current) {
                is DownloadState.Downloading -> Text(stringResource(R.string.pr_test_downloading,
                    (current.fraction * 100).toInt()))
                is DownloadState.Verifying -> Text(stringResource(R.string.pr_test_verifying))
                is DownloadState.Ready -> ShopPrimaryButton(stringResource(R.string.pr_test_install),
                    enabled = !locked, onClick = {
                        val requested = number ?: return@ShopPrimaryButton
                        installing = true
                        scope.launch {
                            try {
                                val latest = signedCandidate(discovery.find(requested))
                                installResult = if (latest == available) installer.install(current.apk, available)
                                    else InstallResult.InvalidApk
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                installResult = InstallResult.Failed
                            } finally { installing = false }
                        }
                    })
                else -> ShopPrimaryButton(stringResource(R.string.pr_test_download),
                    enabled = !locked, onClick = { downloads.start(available) })
            }
            if (current is DownloadState.Failed) Text(stringResource(R.string.pr_test_download_failed))
            if (transferring) ShopSecondaryButton(onClick = downloads::cancel) {
                Text(stringResource(R.string.pr_test_cancel))
            }
            installResult?.let { outcome ->
                Text(stringResource(when (outcome) {
                    InstallResult.Success -> R.string.pr_test_installer_opened
                    InstallResult.PermissionRequired -> R.string.pr_test_permission_required
                    else -> R.string.pr_test_install_failed
                }))
            }
        }
        if (number != null) ShopSecondaryButton(
            enabled = !locked,
            onClick = { open("https://github.com/$PR_BUILD_REPOSITORY/pull/$number/checks") },
        ) { Text(stringResource(R.string.pr_test_open_checks)) }
        if (browserFailure) Text(stringResource(R.string.pr_test_browser_failed), modifier = liveStatus)
        Text(stringResource(R.string.pr_test_install_warning))
    }
}
