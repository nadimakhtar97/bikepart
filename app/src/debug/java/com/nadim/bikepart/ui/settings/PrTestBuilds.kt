package com.nadim.bikepart.ui.settings

import android.content.Intent
import android.net.Uri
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
    var input by rememberSaveable { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<PrBuildInfo?>(null) }
    var failure by remember { mutableStateOf(false) }
    var browserFailure by remember { mutableStateOf(false) }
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
            failure = false
            browserFailure = false
        }, label = stringResource(R.string.pr_test_number), enabled = !checking && !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        ShopPrimaryButton(stringResource(if (checking) R.string.pr_test_checking else R.string.pr_test_check),
            enabled = number != null && !checking && !busy, onClick = {
                val requested = number ?: return@ShopPrimaryButton
                checking = true
                result = null
                failure = false
                scope.launch {
                    try {
                        result = discovery.find(requested)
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
        if (number != null) ShopSecondaryButton(
            enabled = !checking && !busy,
            onClick = { open("https://github.com/$PR_BUILD_REPOSITORY/pull/$number/checks") },
        ) { Text(stringResource(R.string.pr_test_open_checks)) }
        if (browserFailure) Text(stringResource(R.string.pr_test_browser_failed), modifier = liveStatus)
        Text(stringResource(R.string.pr_test_install_warning))
    }
}
