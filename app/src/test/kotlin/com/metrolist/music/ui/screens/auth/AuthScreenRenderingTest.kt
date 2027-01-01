/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.auth

import com.metrolist.music.auth.AuthCapabilities
import com.metrolist.music.viewmodels.AuthFormState
import com.metrolist.music.viewmodels.AuthScreenDestination
import com.metrolist.music.viewmodels.AuthValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AuthScreenRenderingTest {
    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    private fun parseStringsXml(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            map[name] = node.textContent.orEmpty()
        }
        return map
    }

    @Test
    fun `all auth accessibility and screen strings exist in metrolist_strings xml`() {
        val strings = parseStringsXml(resolveProjectFile("app/src/main/res/values/metrolist_strings.xml"))
        val requiredKeys =
            listOf(
                "auth_brand_name",
                "auth_login_title",
                "auth_login_subtitle",
                "auth_signup_title",
                "auth_signup_subtitle",
                "auth_forgot_password_title",
                "auth_forgot_password_subtitle",
                "auth_email_label",
                "auth_password_label",
                "auth_confirm_password_label",
                "auth_password_helper",
                "auth_show_password",
                "auth_hide_password",
                "auth_forgot_password_action",
                "auth_login_button",
                "auth_logging_in",
                "auth_signup_button",
                "auth_creating_account",
                "auth_send_reset_button",
                "auth_sending_reset",
                "auth_back_to_login",
                "auth_back_button_cd",
                "auth_logo_cd",
                "auth_no_account_prompt",
                "auth_have_account_prompt",
                "auth_or_divider",
                "auth_reset_sent_generic",
                "auth_error_email_required",
                "auth_error_email_invalid",
                "auth_error_password_required",
                "auth_error_password_short",
                "auth_error_confirm_password_required",
                "auth_error_password_mismatch",
                "auth_account_title",
                "auth_account_signed_out_desc",
                "auth_account_local_only_desc",
                "auth_account_sign_in_action",
            )
        requiredKeys.forEach { key ->
            val value = strings[key]
            assertTrue("Missing or blank string key: $key", !value.isNullOrBlank())
        }

        val resetMsg = strings.getValue("auth_reset_sent_generic")
        assertTrue(
            "Password reset feedback must be generic to prevent account enumeration",
            resetMsg.contains("if an account exists", ignoreCase = true),
        )
        assertFalse(
            "Local-only account copy must not reference Guest Mode",
            strings.getValue("auth_account_local_only_desc").contains("guest", ignoreCase = true),
        )
    }

    @Test
    fun `all auth drawable assets exist and are non-empty`() {
        val drawables =
            listOf(
                "ic_email.xml",
                "ic_visibility.xml",
                "ic_visibility_off.xml",
                "ic_launcher_sargam.png",
                "ic_google.xml",
                "lock.xml",
                "arrow_back.xml",
                "error.xml",
                "check.xml",
            )
        drawables.forEach { name ->
            val file = resolveProjectFile("app/src/main/res/drawable/$name")
            assertTrue("Drawable must exist and be non-empty: $name", file.isFile && file.length() > 0L)
        }
    }

    @Test
    fun `auth screens enforce GMS-only Google button, accessibility, and responsive layout`() {
        val authScreenSrc = resolveProjectFile("app/src/main/kotlin/com/metrolist/music/ui/screens/auth/AuthScreen.kt").readText()
        val authCompSrc = resolveProjectFile("app/src/main/kotlin/com/metrolist/music/ui/screens/auth/AuthComponents.kt").readText()

        // Google button gated strictly by capabilities.supportsGoogleSignIn
        assertTrue(authScreenSrc.contains("showGoogleSignIn = capabilities.supportsGoogleSignIn"))
        assertTrue(authScreenSrc.contains("if (showGoogleSignIn)"))

        // No Guest Mode or anonymous sign-in controls
        assertFalse(authScreenSrc.contains("LocalGuest"))
        assertFalse(authScreenSrc.contains("signInAnonymously"))

        // Responsive scrollable IME-safe layout
        assertTrue(authScreenSrc.contains("verticalScroll(rememberScrollState())"))
        assertTrue(authScreenSrc.contains("imePadding()"))
        assertTrue(authScreenSrc.contains("widthIn(max = 440.dp)"))

        // Accessibility & keyboard ergonomics
        assertTrue(authCompSrc.contains("heading()"))
        assertTrue(authCompSrc.contains("LiveRegionMode.Polite"))
        assertTrue(authCompSrc.contains("error(errorText)"))
        assertTrue(authCompSrc.contains("KeyboardType.Email"))
        assertTrue(authCompSrc.contains("KeyboardType.Password"))
        assertTrue(authCompSrc.contains("48.dp"))
        assertTrue(authCompSrc.contains("54.dp"))
    }

    @Test
    fun `account settings removes obsolete guest mode UI and uses signOutSargamAuth`() {
        val accountSettingsSrc =
            resolveProjectFile("app/src/main/kotlin/com/metrolist/music/ui/screens/settings/AccountSettings.kt").readText()
        val accountVmSrc =
            resolveProjectFile("app/src/main/kotlin/com/metrolist/music/viewmodels/AccountSettingsViewModel.kt").readText()

        assertFalse(accountSettingsSrc.contains("local_guest_mode_title"))
        assertFalse(accountSettingsSrc.contains("local_guest_mode_desc"))
        assertTrue(accountSettingsSrc.contains("auth_account_title"))
        assertTrue(accountSettingsSrc.contains("auth_account_local_only_desc"))
        assertTrue(accountSettingsSrc.contains("signOutCloud(context)"))
        assertTrue(accountVmSrc.contains("userSessionDataManager.signOutSargamAuth()"))
        assertFalse(accountVmSrc.contains("fun signOutCloud(context: Context? = null) {\n        if (context != null) {\n            GoogleSignInHelper.signOutGoogleClient(context)\n        }\n        googleAuthRepository.signOut()\n    }"))
    }

    @Test
    fun `auth form state tracks validation errors and capabilities cleanly`() {
        val initial = AuthFormState()
        assertEquals(AuthScreenDestination.LOGIN, initial.destination)
        assertFalse(initial.hasInputValidationError())

        val withError = initial.copy(emailError = AuthValidationError.EMAIL_INVALID)
        assertTrue(withError.hasInputValidationError())

        val fossCaps = AuthCapabilities(supportsEmailPassword = true, supportsGoogleSignIn = false, supportsAccountLinking = false)
        assertFalse(fossCaps.supportsGoogleSignIn)

        val gmsCaps = AuthCapabilities(supportsEmailPassword = true, supportsGoogleSignIn = true, supportsAccountLinking = true)
        assertTrue(gmsCaps.supportsGoogleSignIn)
    }
}
