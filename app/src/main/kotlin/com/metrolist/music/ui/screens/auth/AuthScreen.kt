/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.auth

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.R
import com.metrolist.music.auth.AuthCapabilities
import com.metrolist.music.auth.AuthUiState
import com.metrolist.music.auth.GoogleSignInClientOutcome
import com.metrolist.music.auth.GoogleSignInHelper
import com.metrolist.music.auth.SargamAuthRepository
import com.metrolist.music.ui.component.OfflineBanner
import com.metrolist.music.ui.theme.LuminousAmbientBackground
import com.metrolist.music.viewmodels.AuthFormState
import com.metrolist.music.viewmodels.AuthScreenDestination
import com.metrolist.music.viewmodels.SargamAuthViewModel

/**
 * Mandatory Sargam authentication flow hosting Email/Password Login, Sign Up,
 * Forgot Password, and (GMS only) Google Sign-In.
 *
 * No Guest Mode or anonymous login is offered on any variant.
 */
@Composable
fun AuthScreen(
    isOffline: Boolean = false,
    viewModel: SargamAuthViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val formState by viewModel.formState.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val capabilities = viewModel.capabilities
    val activityUnavailableMessage = stringResource(R.string.google_login_activity_unavailable)

    val googleSignInLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartIntentSenderForResult(),
        ) { result ->
            if (!capabilities.supportsGoogleSignIn) return@rememberLauncherForActivityResult
            if (activity == null) {
                viewModel.onGoogleSignInClientError(activityUnavailableMessage)
                return@rememberLauncherForActivityResult
            }
            when (val outcome = GoogleSignInHelper.handleActivityResult(activity, result.resultCode, result.data)) {
                is GoogleSignInClientOutcome.Token -> viewModel.submitGoogleIdToken(outcome.idToken)
                GoogleSignInClientOutcome.Cancelled -> viewModel.onGoogleSignInCancelled()
                is GoogleSignInClientOutcome.Error -> viewModel.onGoogleSignInClientError(outcome.message)
            }
        }

    DisposableEffect(viewModel) {
        onDispose {
            viewModel.clearTransientErrors()
        }
    }

    val onGoogleSignInClick: () -> Unit = {
        if (capabilities.supportsGoogleSignIn) {
            if (activity == null) {
                viewModel.onGoogleSignInClientError(activityUnavailableMessage)
            } else if (viewModel.beginGoogleInteractiveSignIn()) {
                GoogleSignInHelper.requestSignInPendingIntent(
                    activity = activity,
                    onPendingIntentReady = { pendingIntent ->
                        runCatching {
                            googleSignInLauncher.launch(
                                IntentSenderRequest.Builder(pendingIntent).build(),
                            )
                        }.onFailure { e ->
                            viewModel.onGoogleSignInClientError(
                                e.localizedMessage ?: "Unable to launch Google Sign-In.",
                            )
                        }
                    },
                    onError = { message ->
                        viewModel.onGoogleSignInClientError(message)
                    },
                )
            }
        }
    }

    AuthScreenContent(
        formState = formState,
        authState = authState,
        capabilities = capabilities,
        isOffline = isOffline,
        onEmailChanged = viewModel::onEmailChanged,
        onPasswordChanged = viewModel::onPasswordChanged,
        onConfirmPasswordChanged = viewModel::onConfirmPasswordChanged,
        onTogglePasswordVisibility = viewModel::togglePasswordVisibility,
        onToggleConfirmPasswordVisibility = viewModel::toggleConfirmPasswordVisibility,
        onSubmitLogin = viewModel::submitLogin,
        onSubmitSignUp = viewModel::submitSignUp,
        onSubmitPasswordReset = viewModel::submitPasswordReset,
        onNavigate = viewModel::navigateTo,
        onGoogleSignInClick = onGoogleSignInClick,
    )
}

@Composable
internal fun AuthScreenContent(
    formState: AuthFormState,
    authState: AuthUiState,
    capabilities: AuthCapabilities,
    isOffline: Boolean,
    onEmailChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onConfirmPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onToggleConfirmPasswordVisibility: () -> Unit,
    onSubmitLogin: () -> Unit,
    onSubmitSignUp: () -> Unit,
    onSubmitPasswordReset: () -> Unit,
    onNavigate: (AuthScreenDestination) -> Unit,
    onGoogleSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isSubmitting = authState.isInProgress || formState.isGoogleFlowInProgress
    val errorMessage = formState.googleClientError ?: (authState as? AuthUiState.Error)?.message

    LuminousAmbientBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
        ) {
            OfflineBanner(isOffline = isOffline)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = formState.destination,
                    transitionSpec = {
                        val movingForward = targetState.ordinal > initialState.ordinal
                        val enterSlide = slideInHorizontally(tween(240)) { width ->
                            if (movingForward) width / 4 else -width / 4
                        }
                        val exitSlide = slideOutHorizontally(tween(200)) { width ->
                            if (movingForward) -width / 4 else width / 4
                        }
                        (fadeIn(tween(220)) + enterSlide) togetherWith (fadeOut(tween(160)) + exitSlide)
                    },
                    label = "authDestinationTransition",
                    modifier = Modifier.widthIn(max = 440.dp),
                ) { destination ->
                    when (destination) {
                        AuthScreenDestination.LOGIN ->
                            LoginSection(
                                formState = formState,
                                errorMessage = errorMessage,
                                isSubmitting = isSubmitting,
                                showGoogleSignIn = capabilities.supportsGoogleSignIn,
                                onEmailChanged = onEmailChanged,
                                onPasswordChanged = onPasswordChanged,
                                onTogglePasswordVisibility = onTogglePasswordVisibility,
                                onSubmitLogin = onSubmitLogin,
                                onForgotPasswordClick = { onNavigate(AuthScreenDestination.FORGOT_PASSWORD) },
                                onCreateAccountClick = { onNavigate(AuthScreenDestination.SIGN_UP) },
                                onGoogleSignInClick = onGoogleSignInClick,
                            )

                        AuthScreenDestination.SIGN_UP ->
                            SignUpSection(
                                formState = formState,
                                errorMessage = errorMessage,
                                isSubmitting = isSubmitting,
                                onEmailChanged = onEmailChanged,
                                onPasswordChanged = onPasswordChanged,
                                onConfirmPasswordChanged = onConfirmPasswordChanged,
                                onTogglePasswordVisibility = onTogglePasswordVisibility,
                                onToggleConfirmPasswordVisibility = onToggleConfirmPasswordVisibility,
                                onSubmitSignUp = onSubmitSignUp,
                                onBackToLogin = { onNavigate(AuthScreenDestination.LOGIN) },
                            )

                        AuthScreenDestination.FORGOT_PASSWORD ->
                            ForgotPasswordSection(
                                formState = formState,
                                errorMessage = errorMessage,
                                resetSent = authState is AuthUiState.PasswordResetSent,
                                isSubmitting = isSubmitting,
                                onEmailChanged = onEmailChanged,
                                onSubmitPasswordReset = onSubmitPasswordReset,
                                onBackToLogin = { onNavigate(AuthScreenDestination.LOGIN) },
                            )
                    }
                }
            }
        }
    }
}

@Composable
private fun LoginSection(
    formState: AuthFormState,
    errorMessage: String?,
    isSubmitting: Boolean,
    showGoogleSignIn: Boolean,
    onEmailChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onSubmitLogin: () -> Unit,
    onForgotPasswordClick: () -> Unit,
    onCreateAccountClick: () -> Unit,
    onGoogleSignInClick: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SargamAuthBrandHeader(
            title = stringResource(R.string.auth_login_title),
            subtitle = stringResource(R.string.auth_login_subtitle),
        )

        AuthGlassCard {
            AuthEmailField(
                value = formState.email,
                onValueChange = onEmailChanged,
                errorText = resolveValidationErrorText(formState.emailError),
                enabled = !isSubmitting,
                imeAction = ImeAction.Next,
                onImeAction = { focusManager.moveFocus(FocusDirection.Down) },
            )

            AuthPasswordField(
                value = formState.password,
                onValueChange = onPasswordChanged,
                label = stringResource(R.string.auth_password_label),
                placeholder = stringResource(R.string.auth_password_placeholder),
                passwordVisible = formState.passwordVisible,
                onToggleVisibility = onTogglePasswordVisibility,
                errorText = resolveValidationErrorText(formState.passwordError),
                enabled = !isSubmitting,
                imeAction = ImeAction.Done,
                onImeAction = {
                    focusManager.clearFocus()
                    onSubmitLogin()
                },
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = onForgotPasswordClick,
                    enabled = !isSubmitting,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.auth_forgot_password_action),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            AuthFeedbackBanner(
                message = errorMessage,
                isError = true,
            )

            AuthPrimaryButton(
                text = stringResource(R.string.auth_login_button),
                loadingText = stringResource(R.string.auth_logging_in),
                isLoading = isSubmitting && !formState.isGoogleFlowInProgress,
                enabled = !isSubmitting,
                onClick = {
                    focusManager.clearFocus()
                    onSubmitLogin()
                },
            )

            // Google Login is strictly GMS-only; never rendered (even disabled) in FOSS or Izzy.
            if (showGoogleSignIn) {
                AuthOrDivider(modifier = Modifier.padding(vertical = 2.dp))

                GoogleAuthButton(
                    isLoading = formState.isGoogleFlowInProgress,
                    enabled = !isSubmitting,
                    onClick = {
                        focusManager.clearFocus()
                        onGoogleSignInClick()
                    },
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.auth_no_account_prompt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onCreateAccountClick,
                enabled = !isSubmitting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.auth_signup_button),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SignUpSection(
    formState: AuthFormState,
    errorMessage: String?,
    isSubmitting: Boolean,
    onEmailChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onConfirmPasswordChanged: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onToggleConfirmPasswordVisibility: () -> Unit,
    onSubmitSignUp: () -> Unit,
    onBackToLogin: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SargamAuthBrandHeader(
            title = stringResource(R.string.auth_signup_title),
            subtitle = stringResource(R.string.auth_signup_subtitle),
            showBackButton = true,
            onBack = onBackToLogin,
        )

        AuthGlassCard {
            AuthEmailField(
                value = formState.email,
                onValueChange = onEmailChanged,
                errorText = resolveValidationErrorText(formState.emailError),
                enabled = !isSubmitting,
                imeAction = ImeAction.Next,
                onImeAction = { focusManager.moveFocus(FocusDirection.Down) },
            )

            AuthPasswordField(
                value = formState.password,
                onValueChange = onPasswordChanged,
                label = stringResource(R.string.auth_password_label),
                placeholder = stringResource(R.string.auth_password_placeholder),
                passwordVisible = formState.passwordVisible,
                onToggleVisibility = onTogglePasswordVisibility,
                errorText = resolveValidationErrorText(formState.passwordError),
                helperText = stringResource(
                    R.string.auth_password_helper,
                    SargamAuthRepository.MIN_PASSWORD_LENGTH,
                ),
                enabled = !isSubmitting,
                imeAction = ImeAction.Next,
                onImeAction = { focusManager.moveFocus(FocusDirection.Down) },
            )

            AuthPasswordField(
                value = formState.confirmPassword,
                onValueChange = onConfirmPasswordChanged,
                label = stringResource(R.string.auth_confirm_password_label),
                placeholder = stringResource(R.string.auth_confirm_password_placeholder),
                passwordVisible = formState.confirmPasswordVisible,
                onToggleVisibility = onToggleConfirmPasswordVisibility,
                errorText = resolveValidationErrorText(formState.confirmPasswordError),
                enabled = !isSubmitting,
                imeAction = ImeAction.Done,
                onImeAction = {
                    focusManager.clearFocus()
                    onSubmitSignUp()
                },
            )

            AuthFeedbackBanner(
                message = errorMessage,
                isError = true,
            )

            Spacer(modifier = Modifier.height(2.dp))

            AuthPrimaryButton(
                text = stringResource(R.string.auth_signup_button),
                loadingText = stringResource(R.string.auth_creating_account),
                isLoading = isSubmitting,
                enabled = !isSubmitting,
                onClick = {
                    focusManager.clearFocus()
                    onSubmitSignUp()
                },
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.auth_have_account_prompt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onBackToLogin,
                enabled = !isSubmitting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.auth_login_button),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ForgotPasswordSection(
    formState: AuthFormState,
    errorMessage: String?,
    resetSent: Boolean,
    isSubmitting: Boolean,
    onEmailChanged: (String) -> Unit,
    onSubmitPasswordReset: () -> Unit,
    onBackToLogin: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SargamAuthBrandHeader(
            title = stringResource(R.string.auth_forgot_password_title),
            subtitle = stringResource(R.string.auth_forgot_password_subtitle),
            showBackButton = true,
            onBack = onBackToLogin,
        )

        AuthGlassCard {
            AuthEmailField(
                value = formState.email,
                onValueChange = onEmailChanged,
                errorText = resolveValidationErrorText(formState.emailError),
                enabled = !isSubmitting,
                imeAction = ImeAction.Done,
                onImeAction = {
                    focusManager.clearFocus()
                    onSubmitPasswordReset()
                },
            )

            AuthFeedbackBanner(
                message =
                    when {
                        resetSent -> stringResource(R.string.auth_reset_sent_generic)
                        !errorMessage.isNullOrBlank() -> errorMessage
                        else -> null
                    },
                isError = !resetSent && !errorMessage.isNullOrBlank(),
            )

            AuthPrimaryButton(
                text = stringResource(R.string.auth_send_reset_button),
                loadingText = stringResource(R.string.auth_sending_reset),
                isLoading = isSubmitting,
                enabled = !isSubmitting,
                onClick = {
                    focusManager.clearFocus()
                    onSubmitPasswordReset()
                },
            )
        }

        TextButton(
            onClick = onBackToLogin,
            enabled = !isSubmitting,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                text = stringResource(R.string.auth_back_to_login),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
