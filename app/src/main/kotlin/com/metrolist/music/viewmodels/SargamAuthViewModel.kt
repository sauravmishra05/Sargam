/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.auth.AuthAccount
import com.metrolist.music.auth.AuthCapabilities
import com.metrolist.music.auth.AuthFailureKind
import com.metrolist.music.auth.AuthUiState
import com.metrolist.music.auth.SargamAuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class AuthScreenDestination {
    LOGIN,
    SIGN_UP,
    FORGOT_PASSWORD,
}

enum class AuthValidationError {
    EMAIL_REQUIRED,
    EMAIL_INVALID,
    PASSWORD_REQUIRED,
    PASSWORD_TOO_SHORT,
    CONFIRM_PASSWORD_REQUIRED,
    PASSWORDS_DO_NOT_MATCH,
}

data class AuthFormState(
    val destination: AuthScreenDestination = AuthScreenDestination.LOGIN,
    val email: String = "",
    val password: String = "",
    val confirmPassword: String = "",
    val passwordVisible: Boolean = false,
    val confirmPasswordVisible: Boolean = false,
    val emailError: AuthValidationError? = null,
    val passwordError: AuthValidationError? = null,
    val confirmPasswordError: AuthValidationError? = null,
    val googleClientError: String? = null,
    val isGoogleFlowInProgress: Boolean = false,
) {
    fun hasInputValidationError(): Boolean =
        emailError != null || passwordError != null || confirmPasswordError != null
}

/**
 * Lifecycle-aware presentation ViewModel for Sargam authentication screens.
 *
 * Delegates all authentication operations strictly to the shared [SargamAuthRepository]
 * (no duplicate repository or competing auth state). Never logs or persists plaintext passwords.
 */
@HiltViewModel
class SargamAuthViewModel @Inject constructor(
    private val authRepository: SargamAuthRepository,
) : ViewModel() {
    private val _formState = MutableStateFlow(AuthFormState())
    val formState: StateFlow<AuthFormState> = _formState.asStateFlow()

    val authState: StateFlow<AuthUiState> = authRepository.authState
    val currentAccount: StateFlow<AuthAccount?> = authRepository.currentAccount

    val capabilities: AuthCapabilities
        get() = authRepository.capabilities

    fun isBusy(): Boolean = authState.value.isInProgress || _formState.value.isGoogleFlowInProgress

    fun navigateTo(destination: AuthScreenDestination) {
        if (isBusy()) return
        authRepository.clearTransientState()
        _formState.update { current ->
            current.copy(
                destination = destination,
                password = "",
                confirmPassword = "",
                passwordVisible = false,
                confirmPasswordVisible = false,
                emailError = null,
                passwordError = null,
                confirmPasswordError = null,
                googleClientError = null,
            )
        }
    }

    fun onEmailChanged(value: String) {
        if (isBusy()) return
        _formState.update {
            it.copy(
                email = value,
                emailError = null,
                googleClientError = null,
            )
        }
        if (authState.value is AuthUiState.Error || authState.value is AuthUiState.PasswordResetSent) {
            authRepository.clearTransientState()
        }
    }

    fun onPasswordChanged(value: String) {
        if (isBusy()) return
        _formState.update {
            it.copy(
                password = value,
                passwordError = null,
                confirmPasswordError = null,
                googleClientError = null,
            )
        }
        if (authState.value is AuthUiState.Error) {
            authRepository.clearTransientState()
        }
    }

    fun onConfirmPasswordChanged(value: String) {
        if (isBusy()) return
        _formState.update {
            it.copy(
                confirmPassword = value,
                confirmPasswordError = null,
                googleClientError = null,
            )
        }
        if (authState.value is AuthUiState.Error) {
            authRepository.clearTransientState()
        }
    }

    fun togglePasswordVisibility() {
        _formState.update { it.copy(passwordVisible = !it.passwordVisible) }
    }

    fun toggleConfirmPasswordVisibility() {
        _formState.update { it.copy(confirmPasswordVisible = !it.confirmPasswordVisible) }
    }

    fun submitLogin() {
        if (isBusy()) return
        val snapshot = _formState.value
        val emailError = validateEmailField(snapshot.email)
        val passwordError = if (snapshot.password.isEmpty()) AuthValidationError.PASSWORD_REQUIRED else null

        if (emailError != null || passwordError != null) {
            _formState.update {
                it.copy(
                    emailError = emailError,
                    passwordError = passwordError,
                    googleClientError = null,
                )
            }
            return
        }

        _formState.update {
            it.copy(emailError = null, passwordError = null, googleClientError = null)
        }

        viewModelScope.launch {
            try {
                val result = authRepository.signInWithEmail(snapshot.email, snapshot.password)
                if (result is AuthUiState.Authenticated) {
                    clearSensitiveInputs()
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun submitSignUp() {
        if (isBusy()) return
        val snapshot = _formState.value
        val emailError = validateEmailField(snapshot.email)
        val passwordError =
            when {
                snapshot.password.isEmpty() -> AuthValidationError.PASSWORD_REQUIRED
                snapshot.password.length < SargamAuthRepository.MIN_PASSWORD_LENGTH ->
                    AuthValidationError.PASSWORD_TOO_SHORT
                else -> null
            }
        val confirmError =
            when {
                snapshot.confirmPassword.isEmpty() -> AuthValidationError.CONFIRM_PASSWORD_REQUIRED
                snapshot.confirmPassword != snapshot.password -> AuthValidationError.PASSWORDS_DO_NOT_MATCH
                else -> null
            }

        if (emailError != null || passwordError != null || confirmError != null) {
            _formState.update {
                it.copy(
                    emailError = emailError,
                    passwordError = passwordError,
                    confirmPasswordError = confirmError,
                    googleClientError = null,
                )
            }
            return
        }

        _formState.update {
            it.copy(
                emailError = null,
                passwordError = null,
                confirmPasswordError = null,
                googleClientError = null,
            )
        }

        viewModelScope.launch {
            try {
                val result = authRepository.signUpWithEmail(snapshot.email, snapshot.password)
                if (result is AuthUiState.Authenticated) {
                    clearSensitiveInputs()
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun submitPasswordReset() {
        if (isBusy()) return
        val snapshot = _formState.value
        val emailError = validateEmailField(snapshot.email)
        if (emailError != null) {
            _formState.update {
                it.copy(emailError = emailError, googleClientError = null)
            }
            return
        }

        _formState.update { it.copy(emailError = null, googleClientError = null) }

        viewModelScope.launch {
            try {
                authRepository.sendPasswordResetEmail(snapshot.email)
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    /**
     * Acquires the single-flight interactive Google Sign-In flag (GMS only).
     * Returns `false` if Google Sign-In is disabled in this flavor or another flow is active.
     */
    fun beginGoogleInteractiveSignIn(): Boolean {
        if (!capabilities.supportsGoogleSignIn || isBusy()) return false
        authRepository.clearTransientState()
        _formState.update {
            it.copy(isGoogleFlowInProgress = true, googleClientError = null)
        }
        return true
    }

    fun onGoogleSignInCancelled() {
        _formState.update { it.copy(isGoogleFlowInProgress = false) }
    }

    fun onGoogleSignInClientError(message: String) {
        _formState.update {
            it.copy(
                isGoogleFlowInProgress = false,
                googleClientError = message.takeIf { m -> m.isNotBlank() }
                    ?: SargamAuthRepository.sanitizeFailureMessage(AuthFailureKind.GENERAL),
            )
        }
    }

    fun submitGoogleIdToken(idToken: String) {
        if (!capabilities.supportsGoogleSignIn) {
            _formState.update { it.copy(isGoogleFlowInProgress = false) }
            return
        }
        if (authState.value.isInProgress) {
            _formState.update { it.copy(isGoogleFlowInProgress = false) }
            return
        }
        _formState.update {
            it.copy(isGoogleFlowInProgress = false, googleClientError = null)
        }
        viewModelScope.launch {
            try {
                val result = authRepository.signInWithGoogle(idToken)
                if (result is AuthUiState.Authenticated) {
                    clearSensitiveInputs()
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun clearTransientErrors() {
        if (isBusy()) return
        authRepository.clearTransientState()
        _formState.update { it.copy(googleClientError = null) }
    }

    private fun clearSensitiveInputs() {
        _formState.update {
            it.copy(
                password = "",
                confirmPassword = "",
                passwordVisible = false,
                confirmPasswordVisible = false,
                emailError = null,
                passwordError = null,
                confirmPasswordError = null,
                googleClientError = null,
            )
        }
    }

    internal companion object {
        fun validateEmailField(rawEmail: String): AuthValidationError? =
            when {
                rawEmail.isBlank() -> AuthValidationError.EMAIL_REQUIRED
                SargamAuthRepository.validateEmail(rawEmail) == null -> AuthValidationError.EMAIL_INVALID
                else -> null
            }
    }
}
