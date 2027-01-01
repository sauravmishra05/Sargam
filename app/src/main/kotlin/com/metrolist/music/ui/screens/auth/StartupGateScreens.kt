/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.ui.theme.LuminousAmbientBackground

/**
 * Lightweight startup gate shown while backup recovery or auth session restoration runs
 * off the main thread, preventing any flash of the Home screen before authentication completes.
 */
@Composable
fun StartupLoadingScreen(
    isRestoringSession: Boolean,
    modifier: Modifier = Modifier,
) {
    val statusText =
        stringResource(
            if (isRestoringSession) R.string.startup_restoring_session else R.string.startup_loading_message,
        )
    LuminousAmbientBackground(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 360.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SargamAuthBrandHeader(
                    title = stringResource(R.string.auth_brand_name),
                    subtitle = statusText,
                )
                Spacer(modifier = Modifier.height(4.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * Recoverable startup failure screen preserving any valid stored session and offering retry.
 */
@Composable
fun StartupErrorScreen(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LuminousAmbientBackground(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                SargamAuthBrandHeader(
                    title = stringResource(R.string.startup_error_title),
                    subtitle = stringResource(R.string.startup_error_message),
                )
                AuthGlassCard {
                    AuthPrimaryButton(
                        text = stringResource(R.string.startup_retry_action),
                        loadingText = stringResource(R.string.startup_loading_message),
                        isLoading = false,
                        enabled = true,
                        onClick = onRetry,
                    )
                }
            }
        }
    }
}
