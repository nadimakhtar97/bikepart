package com.nadim.bikepart.ui.onboarding

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.nadim.bikepart.R
import com.nadim.bikepart.ui.components.ShopPrimaryButton
import com.nadim.bikepart.ui.components.ShopRouteAppBar
import com.nadim.bikepart.ui.components.ShopRouteScaffoldModifier
import com.nadim.bikepart.ui.components.ShopSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Composable
fun OnboardingRoute(
    onboardingStore: OnboardingStore,
    auth: FirebaseAuth,
    onCompleted: () -> Unit,
) {
    val initialProfile = onboardingStore.current()
    var name by remember { mutableStateOf(initialProfile.name) }
    var phone by remember { mutableStateOf(initialProfile.phone) }
    var email by remember { mutableStateOf(initialProfile.email) }
    var googleUid by remember { mutableStateOf(initialProfile.googleUid) }

    var nameError by remember { mutableStateOf<String?>(null) }
    var phoneError by remember { mutableStateOf<String?>(null) }
    var emailError by remember { mutableStateOf<String?>(null) }

    var busy by remember { mutableStateOf(false) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val credentials = remember(context) { CredentialManager.create(context) }
    val webClientId = stringResource(R.string.default_web_client_id)

    fun validate(): Boolean {
        var valid = true
        val trimmedName = name.trim()
        val trimmedPhone = phone.trim()
        val trimmedEmail = email.trim()

        if (trimmedName.isBlank()) {
            nameError = context.getString(R.string.onboarding_name_error)
            valid = false
        } else {
            nameError = null
        }

        if (trimmedPhone.isBlank() || trimmedPhone.filter { it.isDigit() }.length < 10) {
            phoneError = context.getString(R.string.onboarding_phone_error)
            valid = false
        } else {
            phoneError = null
        }

        if (trimmedEmail.isBlank() || !trimmedEmail.contains("@") || !trimmedEmail.contains(".")) {
            emailError = context.getString(R.string.onboarding_email_error)
            valid = false
        } else {
            emailError = null
        }
        return valid
    }

    Scaffold(
        modifier = ShopRouteScaffoldModifier,
        topBar = {
            ShopRouteAppBar(
                title = stringResource(R.string.onboarding_title),
                showBack = false,
                enabled = !busy,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.onboarding_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.onboarding_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Google Sign-In Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ShopSecondaryButton(
                        enabled = !busy && activity != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("onboarding_google_button"),
                        onClick = {
                            busy = true
                            errorMessage = null
                            infoMessage = null
                            scope.launch {
                                try {
                                    val option = GetSignInWithGoogleOption.Builder(webClientId).build()
                                    val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                                    val credential = credentials.getCredential(checkNotNull(activity), request).credential
                                    check(
                                        credential is CustomCredential &&
                                            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
                                    )
                                    val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                                    val token = googleCredential.idToken
                                    auth.signInWithGoogleToken(token)

                                    val signedUser = auth.currentUser
                                    if (signedUser != null) {
                                        googleUid = signedUser.uid
                                        if (signedUser.displayName?.isNotBlank() == true) {
                                            name = signedUser.displayName.orEmpty()
                                        }
                                        if (signedUser.email?.isNotBlank() == true) {
                                            email = signedUser.email.orEmpty()
                                        }
                                        if (signedUser.phoneNumber?.isNotBlank() == true) {
                                            phone = signedUser.phoneNumber.orEmpty()
                                        }
                                        infoMessage = context.getString(R.string.onboarding_google_connected)
                                    }
                                } catch (_: GetCredentialCancellationException) {
                                    errorMessage = context.getString(R.string.onboarding_google_canceled)
                                } catch (_: NoCredentialException) {
                                    errorMessage = context.getString(R.string.google_account_no_credential)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (e: Exception) {
                                    errorMessage = context.getString(R.string.google_account_sign_in_failed)
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.padding(end = 8.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        Text(
                            text = if (googleUid != null) {
                                stringResource(R.string.onboarding_google_connected)
                            } else {
                                stringResource(R.string.onboarding_google_button)
                            },
                        )
                    }

                    if (infoMessage != null) {
                        Text(
                            text = infoMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            if (errorMessage != null) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Text(
                text = stringResource(R.string.onboarding_review_notice),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )

            // Name Field
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameError = null
                },
                label = { Text(stringResource(R.string.onboarding_name_label)) },
                leadingIcon = {
                    Icon(Icons.Default.Person, contentDescription = stringResource(R.string.onboarding_name_label))
                },
                isError = nameError != null,
                supportingText = nameError?.let { { Text(it) } },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding_name_input"),
            )

            // Phone Field
            OutlinedTextField(
                value = phone,
                onValueChange = {
                    phone = it
                    phoneError = null
                },
                label = { Text(stringResource(R.string.onboarding_phone_label)) },
                leadingIcon = {
                    Icon(Icons.Default.Phone, contentDescription = stringResource(R.string.onboarding_phone_label))
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                isError = phoneError != null,
                supportingText = phoneError?.let { { Text(it) } },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding_phone_input"),
            )

            // Email Field
            OutlinedTextField(
                value = email,
                onValueChange = {
                    email = it
                    emailError = null
                },
                label = { Text(stringResource(R.string.onboarding_email_label)) },
                leadingIcon = {
                    Icon(Icons.Default.Email, contentDescription = stringResource(R.string.onboarding_email_label))
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                isError = emailError != null,
                supportingText = emailError?.let { { Text(it) } },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding_email_input"),
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Primary Continue Button
            ShopPrimaryButton(
                label = stringResource(R.string.onboarding_continue_button),
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding_continue_button"),
                onClick = {
                    if (validate()) {
                        onboardingStore.updateProfile(
                            name = name,
                            phone = phone,
                            email = email,
                            googleUid = googleUid,
                            offlineMode = false,
                            completed = true,
                        )
                        onCompleted()
                    }
                },
            )

            // Offline Mode Button
            ShopSecondaryButton(
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding_offline_button"),
                onClick = {
                    val finalName = name.trim().ifBlank { "Local Operator" }
                    val finalPhone = phone.trim().ifBlank { "0000000000" }
                    val finalEmail = email.trim().ifBlank { "offline@bikepart.local" }
                    onboardingStore.setOfflineMode(finalName, finalPhone, finalEmail)
                    onCompleted()
                },
            ) {
                Text(stringResource(R.string.onboarding_continue_offline))
            }
        }
    }
}

private suspend fun FirebaseAuth.signInWithGoogleToken(token: String) = suspendCancellableCoroutine<Unit> { continuation ->
    signInWithCredential(GoogleAuthProvider.getCredential(token, null)).addOnCompleteListener { task ->
        when {
            task.isCanceled -> continuation.cancel()
            task.isSuccessful -> continuation.resume(Unit)
            else -> continuation.resumeWithException(checkNotNull(task.exception))
        }
    }
}
