package com.nadim.bikepart.ui.account

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.ClearCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.R
import com.nadim.bikepart.ShopViewModel
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteColumn
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import com.nadim.bikepart.ui.components.ShopTextField
import kotlinx.coroutines.launch

internal fun OnboardingFieldError.messageRes(): Int = when (this) {
    OnboardingFieldError.NameTooShort -> R.string.onboarding_name_too_short
    OnboardingFieldError.NameTooLong -> R.string.onboarding_name_too_long
    OnboardingFieldError.NameInvalidCharacters -> R.string.onboarding_name_invalid
    OnboardingFieldError.PhoneInvalid -> R.string.onboarding_phone_invalid
}

@Composable
internal fun OnboardingRoute(model: ShopViewModel) {
    val auth = model.auth
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentials = remember(context) { CredentialManager.create(context) }
    var signOutBusy by remember { mutableStateOf(false) }
    var signOutMessage by remember { mutableStateOf<Int?>(null) }
    val busy by model.onboardingBusy.collectAsStateWithLifecycle()
    val errorRes by model.onboardingError.collectAsStateWithLifecycle()
    var user by remember(auth) { mutableStateOf(auth.currentUser) }
    var signInBusy by remember { mutableStateOf(false) }
    var signInMessage by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { user = it.currentUser }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.google_account),
                showBack = false,
                enabled = !busy && !signInBusy && !signOutBusy,
            )
        },
    ) { padding ->
        val account = user
        if (account == null) {
            ShopRouteColumn(contentPadding = padding) {
                GoogleSignInButton(auth, { signInBusy = it }, { signInMessage = it }, Modifier.fillMaxWidth())
                signInMessage?.let {
                    Text(
                        stringResource(it),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        } else {
            OnboardingForm(
                initialName = account.displayName.orEmpty(),
                busy = busy || signOutBusy,
                errorRes = errorRes,
                onSubmit = model::submitOnboarding,
                footer = {
                    ShopSecondaryButton(
                        enabled = !signOutBusy && !busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            signOutBusy = true
                            signOutMessage = null
                            scope.launch {
                                try {
                                    auth.signOut()
                                    credentials.clearCredentialState(ClearCredentialStateRequest())
                                } catch (_: ClearCredentialException) {
                                    signOutMessage = R.string.google_account_clear_failed
                                } finally {
                                    signOutBusy = false
                                }
                            }
                        },
                    ) {
                        Text(stringResource(if (signOutBusy) R.string.google_account_signing_out else R.string.google_account_sign_out))
                    }
                    signOutMessage?.let {
                        Text(
                            stringResource(it),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                contentPadding = padding,
            )
        }
    }
}

@Composable
internal fun OnboardingForm(
    initialName: String,
    busy: Boolean,
    errorRes: Int?,
    onSubmit: (name: String, phone: String) -> Unit,
    footer: @Composable ColumnScope.() -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var phone by remember { mutableStateOf("") }
    var showErrors by remember { mutableStateOf(false) }
    val nameError = if (showErrors) OnboardingValidator.validateName(name) else null
    val phoneError = if (showErrors) OnboardingValidator.validatePhone(phone) else null
    ShopRouteColumn(contentPadding = contentPadding) {
        Text(stringResource(R.string.onboarding_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.onboarding_subtitle), style = MaterialTheme.typography.bodyMedium)
        val nameErrorText = nameError?.let { stringResource(it.messageRes()) }
        ShopTextField(
            name, { name = it }, stringResource(R.string.onboarding_name),
            modifier = Modifier.testTag("onboarding-name"),
            supporting = nameErrorText,
            error = nameErrorText,
        )
        val phoneErrorText = phoneError?.let { stringResource(it.messageRes()) }
        ShopTextField(
            phone, { phone = it }, stringResource(R.string.onboarding_phone),
            modifier = Modifier.testTag("onboarding-phone"),
            supporting = phoneErrorText,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            error = phoneErrorText,
        )
        if (errorRes != null) {
            Text(
                stringResource(errorRes), color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        ShopPrimaryButton(
            stringResource(R.string.onboarding_submit), enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("onboarding-submit"),
        ) {
            showErrors = true
            if (OnboardingValidator.validateName(name) == null &&
                OnboardingValidator.validatePhone(phone) == null
            ) {
                onSubmit(name, OnboardingValidator.normalizePhone(phone))
            }
        }
        footer()
    }
}
