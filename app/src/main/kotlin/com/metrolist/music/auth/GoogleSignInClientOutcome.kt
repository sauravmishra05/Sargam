/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.auth

sealed class GoogleSignInClientOutcome {
    data class Token(val idToken: String) : GoogleSignInClientOutcome()
    object Cancelled : GoogleSignInClientOutcome()
    data class Error(val message: String) : GoogleSignInClientOutcome()
}
