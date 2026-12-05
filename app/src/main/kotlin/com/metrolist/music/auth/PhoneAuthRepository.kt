/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

import android.app.Activity
import com.google.firebase.FirebaseException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed class PhoneAuthState {
    object Idle : PhoneAuthState()
    object SendingOtp : PhoneAuthState()
    data class OtpSent(
        val verificationId: String,
        val token: PhoneAuthProvider.ForceResendingToken?
    ) : PhoneAuthState()
    object VerifyingOtp : PhoneAuthState()
    data class Success(
        val phoneNumber: String,
        val uid: String
    ) : PhoneAuthState()
    data class Error(val message: String) : PhoneAuthState()
}

@Singleton
class PhoneAuthRepository @Inject constructor() {
    private val firebaseAuth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }

    private val _authState = MutableStateFlow<PhoneAuthState>(PhoneAuthState.Idle)
    val authState: StateFlow<PhoneAuthState> = _authState.asStateFlow()

    private val _currentUser = MutableStateFlow<FirebaseUser?>(null)
    val currentUser: StateFlow<FirebaseUser?> = _currentUser.asStateFlow()

    init {
        runCatching {
            _currentUser.value = firebaseAuth.currentUser
            firebaseAuth.addAuthStateListener { auth ->
                _currentUser.value = auth.currentUser
            }
        }.onFailure { e ->
            Timber.w(e, "Firebase Auth not available or google-services missing")
        }
    }

    val isLoggedIn: Boolean
        get() = currentUser.value != null

    val userPhoneNumber: String?
        get() = currentUser.value?.phoneNumber?.takeIf { it.isNotBlank() }
            ?: currentUser.value?.email
            ?: currentUser.value?.displayName

    val userId: String?
        get() = currentUser.value?.uid

    fun sendOtp(
        phoneNumber: String,
        activity: Activity,
        resendToken: PhoneAuthProvider.ForceResendingToken? = null
    ) {
        _authState.value = PhoneAuthState.SendingOtp

        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                Timber.tag("PhoneAuth").d("Verification completed automatically")
                signInWithCredential(credential)
            }

            override fun onVerificationFailed(e: FirebaseException) {
                Timber.tag("PhoneAuth").e(e, "Verification failed")
                _authState.value = PhoneAuthState.Error(e.localizedMessage ?: "OTP verification failed")
            }

            override fun onCodeSent(
                verificationId: String,
                token: PhoneAuthProvider.ForceResendingToken
            ) {
                Timber.tag("PhoneAuth").d("Code sent successfully, verificationId=$verificationId")
                _authState.value = PhoneAuthState.OtpSent(verificationId, token)
            }
        }

        val optionsBuilder = PhoneAuthOptions.newBuilder(firebaseAuth)
            .setPhoneNumber(phoneNumber)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(activity)
            .setCallbacks(callbacks)

        if (resendToken != null) {
            optionsBuilder.setForceResendingToken(resendToken)
        }

        try {
            PhoneAuthProvider.verifyPhoneNumber(optionsBuilder.build())
        } catch (e: Exception) {
            Timber.tag("PhoneAuth").e(e, "Failed to initiate PhoneAuth")
            _authState.value = PhoneAuthState.Error(e.localizedMessage ?: "Failed to send OTP")
        }
    }

    fun verifyOtp(verificationId: String, code: String) {
        _authState.value = PhoneAuthState.VerifyingOtp
        try {
            val credential = PhoneAuthProvider.getCredential(verificationId, code)
            signInWithCredential(credential)
        } catch (e: Exception) {
            Timber.tag("PhoneAuth").e(e, "Invalid OTP credential")
            _authState.value = PhoneAuthState.Error("Invalid OTP entered")
        }
    }

    fun signInWithGoogle(idToken: String) {
        _authState.value = PhoneAuthState.VerifyingOtp
        try {
            val credential = GoogleAuthProvider.getCredential(idToken, null)
            signInWithCredential(credential)
        } catch (e: Exception) {
            Timber.tag("PhoneAuth").e(e, "Google Sign-In credential error")
            _authState.value = PhoneAuthState.Error("Google Sign-In failed")
        }
    }

    private fun signInWithCredential(credential: AuthCredential) {
        firebaseAuth.signInWithCredential(credential)
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val user = task.result?.user
                    val phoneOrEmail = user?.phoneNumber?.takeIf { it.isNotBlank() }
                        ?: user?.email
                        ?: user?.displayName
                        ?: "User"
                    val uid = user?.uid ?: ""
                    Timber.tag("PhoneAuth").i("Auth successful for $phoneOrEmail ($uid)")
                    _currentUser.value = user
                    _authState.value = PhoneAuthState.Success(phoneOrEmail, uid)
                } else {
                    val msg = task.exception?.localizedMessage ?: "Sign in failed"
                    Timber.tag("PhoneAuth").e(task.exception, "Sign in failed")
                    _authState.value = PhoneAuthState.Error(msg)
                }
            }
    }

    fun signOut() {
        try {
            firebaseAuth.signOut()
            _currentUser.value = null
            _authState.value = PhoneAuthState.Idle
            Timber.tag("PhoneAuth").i("Signed out successfully")
        } catch (e: Exception) {
            Timber.tag("PhoneAuth").e(e, "Error during sign out")
        }
    }

    fun resetState() {
        _authState.value = PhoneAuthState.Idle
    }
}
