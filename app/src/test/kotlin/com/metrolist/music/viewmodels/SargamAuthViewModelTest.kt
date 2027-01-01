/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.app.Application
import android.os.Looper
import com.metrolist.music.auth.AuthAccount
import com.metrolist.music.auth.AuthCapabilities
import com.metrolist.music.auth.AuthFailureKind
import com.metrolist.music.auth.AuthGatewayResult
import com.metrolist.music.auth.AuthUiState
import com.metrolist.music.auth.GOOGLE_AUTH_PROVIDER_ID
import com.metrolist.music.auth.PASSWORD_AUTH_PROVIDER_ID
import com.metrolist.music.auth.PasswordResetResult
import com.metrolist.music.auth.SargamAuthGateway
import com.metrolist.music.auth.SargamAuthRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SargamAuthViewModelTest {
    private class FakeAuthGateway(
        override val capabilities: AuthCapabilities =
            AuthCapabilities(
                supportsEmailPassword = true,
                supportsGoogleSignIn = true,
                supportsAccountLinking = true,
            ),
    ) : SargamAuthGateway {
        var nextSignUp: AuthGatewayResult =
            AuthGatewayResult.Success(
                AuthAccount("uid-signup", "new@example.com", providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID)),
            )
        var nextSignIn: AuthGatewayResult =
            AuthGatewayResult.Success(
                AuthAccount("uid-login", "user@example.com", providerIds = setOf(PASSWORD_AUTH_PROVIDER_ID)),
            )
        var nextReset: PasswordResetResult = PasswordResetResult.Sent
        var nextGoogle: AuthGatewayResult =
            AuthGatewayResult.Success(
                AuthAccount("uid-google", "g@example.com", providerIds = setOf(GOOGLE_AUTH_PROVIDER_ID)),
            )
        var signInGate: CompletableDeferred<Unit>? = null

        val signUpCalls = AtomicInteger(0)
        val signInCalls = AtomicInteger(0)
        val resetCalls = AtomicInteger(0)
        val googleCalls = AtomicInteger(0)

        override fun currentAccount(): AuthAccount? = null
        override fun observeAuthState(onChanged: (AuthAccount?) -> Unit) = Unit

        override suspend fun signUpWithEmail(email: String, password: String): AuthGatewayResult {
            signUpCalls.incrementAndGet()
            return nextSignUp
        }

        override suspend fun signInWithEmail(email: String, password: String): AuthGatewayResult {
            signInCalls.incrementAndGet()
            signInGate?.await()
            return nextSignIn
        }

        override suspend fun sendPasswordResetEmail(email: String): PasswordResetResult {
            resetCalls.incrementAndGet()
            return nextReset
        }

        override suspend fun signInWithGoogle(idToken: String): AuthGatewayResult {
            googleCalls.incrementAndGet()
            return nextGoogle
        }

        override suspend fun linkGoogleCredential(idToken: String): AuthGatewayResult =
            AuthGatewayResult.Failure(AuthFailureKind.CONFIGURATION, "unused")

        override suspend fun signOut() = Unit
    }

    private fun createVm(
        supportsGoogle: Boolean = false,
    ): Pair<FakeAuthGateway, SargamAuthViewModel> {
        val gateway =
            FakeAuthGateway(
                capabilities =
                    AuthCapabilities(
                        supportsEmailPassword = true,
                        supportsGoogleSignIn = supportsGoogle,
                        supportsAccountLinking = supportsGoogle,
                    ),
            )
        val vm = SargamAuthViewModel(SargamAuthRepository(gateway))
        return gateway to vm
    }

    private fun drainMainLooper() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `login validates empty and invalid email fields before calling repository`() {
        val (gateway, vm) = createVm()

        vm.submitLogin()
        assertEquals(AuthValidationError.EMAIL_REQUIRED, vm.formState.value.emailError)
        assertEquals(AuthValidationError.PASSWORD_REQUIRED, vm.formState.value.passwordError)
        assertEquals(0, gateway.signInCalls.get())

        vm.onEmailChanged("not-an-email")
        vm.onPasswordChanged("secret123")
        vm.submitLogin()
        assertEquals(AuthValidationError.EMAIL_INVALID, vm.formState.value.emailError)
        assertNull(vm.formState.value.passwordError)
        assertEquals(0, gateway.signInCalls.get())
    }

    @Test
    fun `login success authenticates and clears plaintext password from state`() =
        runBlocking {
            val (gateway, vm) = createVm()

            vm.onEmailChanged("user@example.com")
            vm.onPasswordChanged("strongPass1!")
            vm.submitLogin()
            drainMainLooper()

            assertEquals(1, gateway.signInCalls.get())
            assertTrue(vm.authState.value is AuthUiState.Authenticated)
            assertEquals("", vm.formState.value.password)
            assertFalse(vm.formState.value.passwordVisible)
        }

    @Test
    fun `login failure exposes sanitized error message without raw details`() =
        runBlocking {
            val (gateway, vm) = createVm()
            gateway.nextSignIn =
                AuthGatewayResult.Failure(
                    kind = AuthFailureKind.INVALID_CREDENTIALS,
                    message = "INTERNAL_RAW_FIREBASE_ERROR_SECRET",
                )

            vm.onEmailChanged("user@example.com")
            vm.onPasswordChanged("wrongPass")
            vm.submitLogin()
            drainMainLooper()

            val error = vm.authState.value as AuthUiState.Error
            assertEquals(AuthFailureKind.INVALID_CREDENTIALS, error.kind)
            assertFalse(error.message.contains("INTERNAL_RAW_FIREBASE_ERROR_SECRET"))
        }

    @Test
    fun `sign up validates password length, confirmation mismatch, and empty fields`() {
        val (gateway, vm) = createVm()
        vm.navigateTo(AuthScreenDestination.SIGN_UP)

        vm.submitSignUp()
        assertEquals(AuthValidationError.EMAIL_REQUIRED, vm.formState.value.emailError)
        assertEquals(AuthValidationError.PASSWORD_REQUIRED, vm.formState.value.passwordError)
        assertEquals(AuthValidationError.CONFIRM_PASSWORD_REQUIRED, vm.formState.value.confirmPasswordError)
        assertEquals(0, gateway.signUpCalls.get())

        vm.onEmailChanged("new@example.com")
        vm.onPasswordChanged("12345")
        vm.onConfirmPasswordChanged("12345")
        vm.submitSignUp()
        assertEquals(AuthValidationError.PASSWORD_TOO_SHORT, vm.formState.value.passwordError)
        assertEquals(0, gateway.signUpCalls.get())

        vm.onPasswordChanged("strongPass1!")
        vm.onConfirmPasswordChanged("differentPass")
        vm.submitSignUp()
        assertEquals(AuthValidationError.PASSWORDS_DO_NOT_MATCH, vm.formState.value.confirmPasswordError)
        assertEquals(0, gateway.signUpCalls.get())
    }

    @Test
    fun `sign up success clears passwords and failure surfaces sanitized error`() =
        runBlocking {
            val (gateway, vm) = createVm()
            vm.navigateTo(AuthScreenDestination.SIGN_UP)
            vm.onEmailChanged("new@example.com")
            vm.onPasswordChanged("strongPass1!")
            vm.onConfirmPasswordChanged("strongPass1!")
            vm.togglePasswordVisibility()
            vm.toggleConfirmPasswordVisibility()
            assertTrue(vm.formState.value.passwordVisible)
            assertTrue(vm.formState.value.confirmPasswordVisible)

            vm.submitSignUp()
            drainMainLooper()

            assertEquals(1, gateway.signUpCalls.get())
            assertTrue(vm.authState.value is AuthUiState.Authenticated)
            assertEquals("", vm.formState.value.password)
            assertEquals("", vm.formState.value.confirmPassword)
            assertFalse(vm.formState.value.passwordVisible)
            assertFalse(vm.formState.value.confirmPasswordVisible)

            val (failGateway, failVm) = createVm()
            failGateway.nextSignUp =
                AuthGatewayResult.Failure(AuthFailureKind.EMAIL_ALREADY_IN_USE, "raw-email-exists")
            failVm.navigateTo(AuthScreenDestination.SIGN_UP)
            failVm.onEmailChanged("existing@example.com")
            failVm.onPasswordChanged("strongPass1!")
            failVm.onConfirmPasswordChanged("strongPass1!")
            failVm.submitSignUp()
            drainMainLooper()
            val err = failVm.authState.value as AuthUiState.Error
            assertEquals(AuthFailureKind.EMAIL_ALREADY_IN_USE, err.kind)
            assertFalse(err.message.contains("raw-email-exists"))
        }

    @Test
    fun `password reset validates email and emits generic PasswordResetSent`() =
        runBlocking {
            val (gateway, vm) = createVm()
            vm.navigateTo(AuthScreenDestination.FORGOT_PASSWORD)

            vm.submitPasswordReset()
            assertEquals(AuthValidationError.EMAIL_REQUIRED, vm.formState.value.emailError)
            assertEquals(0, gateway.resetCalls.get())

            vm.onEmailChanged("invalid")
            vm.submitPasswordReset()
            assertEquals(AuthValidationError.EMAIL_INVALID, vm.formState.value.emailError)
            assertEquals(0, gateway.resetCalls.get())

            vm.onEmailChanged("maybe@example.com")
            vm.submitPasswordReset()
            drainMainLooper()
            assertEquals(1, gateway.resetCalls.get())
            assertEquals(AuthUiState.PasswordResetSent, vm.authState.value)
        }

    @Test
    fun `loading state blocks duplicate submissions and navigation until finished`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val (gateway, vm) = createVm()
            gateway.signInGate = gate

            vm.onEmailChanged("user@example.com")
            vm.onPasswordChanged("strongPass1!")
            vm.submitLogin()
            drainMainLooper()

            assertTrue(vm.authState.value.isInProgress)
            assertTrue(vm.isBusy())

            // Duplicate login and navigation must be ignored while loading
            vm.submitLogin()
            vm.navigateTo(AuthScreenDestination.SIGN_UP)
            assertEquals(AuthScreenDestination.LOGIN, vm.formState.value.destination)
            assertEquals(1, gateway.signInCalls.get())

            gate.complete(Unit)
            drainMainLooper()
            assertTrue(vm.authState.value is AuthUiState.Authenticated)
        }

    @Test
    fun `google login obeys flavor capabilities and handles cancel and client error`() =
        runBlocking {
            val (fossGateway, fossVm) = createVm(supportsGoogle = false)
            assertFalse(fossVm.capabilities.supportsGoogleSignIn)
            assertFalse(fossVm.beginGoogleInteractiveSignIn())
            fossVm.submitGoogleIdToken("tok-ignored")
            drainMainLooper()
            assertEquals(0, fossGateway.googleCalls.get())

            val (gmsGateway, gmsVm) = createVm(supportsGoogle = true)
            assertTrue(gmsVm.capabilities.supportsGoogleSignIn)
            assertTrue(gmsVm.beginGoogleInteractiveSignIn())
            assertTrue(gmsVm.formState.value.isGoogleFlowInProgress)

            gmsVm.onGoogleSignInCancelled()
            assertFalse(gmsVm.formState.value.isGoogleFlowInProgress)

            gmsVm.onGoogleSignInClientError("Play Services unavailable")
            assertEquals("Play Services unavailable", gmsVm.formState.value.googleClientError)

            gmsVm.submitGoogleIdToken("valid-id-token")
            drainMainLooper()
            assertEquals(1, gmsGateway.googleCalls.get())
            assertTrue(gmsVm.authState.value is AuthUiState.Authenticated)
            assertNull(gmsVm.formState.value.googleClientError)
        }

    @Test
    fun `switching destinations clears sensitive password fields and validation errors`() {
        val (_, vm) = createVm()
        vm.onEmailChanged("bad")
        vm.onPasswordChanged("secret123")
        vm.togglePasswordVisibility()
        vm.submitLogin()
        assertEquals(AuthValidationError.EMAIL_INVALID, vm.formState.value.emailError)

        vm.navigateTo(AuthScreenDestination.SIGN_UP)
        assertEquals(AuthScreenDestination.SIGN_UP, vm.formState.value.destination)
        assertEquals("", vm.formState.value.password)
        assertEquals("", vm.formState.value.confirmPassword)
        assertFalse(vm.formState.value.passwordVisible)
        assertNull(vm.formState.value.emailError)
        assertNull(vm.formState.value.passwordError)
    }
}
