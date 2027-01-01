package com.metrolist.music.ui.component

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.mediarouter.media.MediaRouter
import com.metrolist.music.R
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.liquidGlassCard
import com.metrolist.music.ui.theme.pressScaleEffect

@Composable
fun CastPickerSheet(
    routes: List<MediaRouter.RouteInfo>,
    isConnecting: Boolean,
    onRouteSelected: (MediaRouter.RouteInfo) -> Unit,
    onDisconnect: () -> Unit,
    currentlyConnectedRoute: MediaRouter.RouteInfo?,
    modifier: Modifier = Modifier,
    isCasting: Boolean = currentlyConnectedRoute != null,
    connectedDeviceName: String? = currentlyConnectedRoute?.name,
    isScanning: Boolean = false,
    hasActiveMedia: Boolean = true,
    connectionError: String? = null,
    castServiceUnavailable: Boolean = false,
    onRetryScan: (() -> Unit)? = null,
    onDismissError: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accentColor = if (isDark) SargamEmeraldAccent else MaterialTheme.colorScheme.primary
    val rowShape = RoundedCornerShape(18.dp)
    val rowBg =
        if (isDark) Color.White.copy(alpha = 0.06f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val activeRowBg = accentColor.copy(alpha = if (isDark) 0.16f else 0.12f)
    val errorBg = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.85f else 0.92f)
    val errorContent = MaterialTheme.colorScheme.onErrorContainer

    val showConnected = isCasting || currentlyConnectedRoute != null
    val resolvedConnectedName = connectedDeviceName?.takeIf { it.isNotBlank() }
        ?: currentlyConnectedRoute?.name
        ?: stringResource(R.string.google_cast)

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = if (isDark) 0.18f else 0.12f)),
            ) {
                Icon(
                    painter = painterResource(
                        if (showConnected) R.drawable.cast_connected else R.drawable.cast,
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = accentColor,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = stringResource(
                    if (showConnected) R.string.cast_casting else R.string.cast_to_device,
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (isScanning && !isConnecting && !showConnected) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = accentColor,
                )
            } else if (onRetryScan != null && !isConnecting && !showConnected) {
                val retryScanLabel = stringResource(R.string.cast_retry_scan)
                IconButton(
                    onClick = onRetryScan,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = retryScanLabel },
                ) {
                    Icon(
                        painter = painterResource(R.drawable.refresh),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            if (onClose != null) {
                val closeLabel = stringResource(R.string.close)
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = closeLabel },
                ) {
                    Icon(
                        painter = painterResource(R.drawable.close),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        // Connection / SDK error banner
        val displayError = connectionError ?: if (castServiceUnavailable) {
            stringResource(R.string.cast_unavailable)
        } else {
            null
        }
        if (displayError != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(errorBg)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.error),
                    contentDescription = null,
                    tint = errorContent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = displayError,
                    style = MaterialTheme.typography.bodySmall,
                    color = errorContent,
                    modifier = Modifier.weight(1f),
                )
                if (onDismissError != null && connectionError != null) {
                    IconButton(
                        onClick = onDismissError,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.close),
                            contentDescription = stringResource(R.string.close),
                            tint = errorContent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        // Hint when no song is active yet
        if (!hasActiveMedia && !showConnected) {
            Text(
                text = stringResource(R.string.cast_play_song_first),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }

        when {
            isConnecting -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .liquidGlassCard(
                            shape = rowShape,
                            backgroundColor = rowBg,
                            elevation = 0.dp,
                            isDark = isDark,
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = accentColor,
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        text = stringResource(R.string.cast_connecting),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onDisconnect,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(android.R.string.cancel),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            showConnected -> {
                val disconnectInteraction = remember { MutableInteractionSource() }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .liquidGlassCard(
                            shape = rowShape,
                            backgroundColor = activeRowBg,
                            elevation = 0.dp,
                            isDark = isDark,
                        )
                        .pressScaleEffect(
                            targetScale = 0.98f,
                            interactionSource = disconnectInteraction,
                        )
                        .clickable(
                            interactionSource = disconnectInteraction,
                            indication = LocalIndication.current,
                            role = Role.Button,
                            onClick = onDisconnect,
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.cast_connected),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = accentColor,
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = resolvedConnectedName,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.cast_connected),
                            style = MaterialTheme.typography.bodySmall,
                            color = accentColor,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.cast_disconnect),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            routes.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlassCard(
                            shape = RoundedCornerShape(22.dp),
                            backgroundColor = rowBg,
                            elevation = 0.dp,
                            isDark = isDark,
                        )
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.cast),
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = stringResource(
                            if (isScanning) R.string.cast_scanning else R.string.cast_no_devices,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.cast_no_devices_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (onRetryScan != null && !isScanning) {
                        Spacer(modifier = Modifier.height(16.dp))
                        FilledTonalButton(
                            onClick = onRetryScan,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = accentColor.copy(alpha = if (isDark) 0.22f else 0.16f),
                                contentColor = accentColor,
                            ),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.refresh),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.cast_retry_scan))
                        }
                    }
                }
            }

            else -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    items(
                        items = routes,
                        key = { it.id },
                    ) { route ->
                        val itemInteraction = remember(route.id) { MutableInteractionSource() }
                        val enabled = hasActiveMedia && !castServiceUnavailable
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .liquidGlassCard(
                                    shape = rowShape,
                                    backgroundColor = rowBg,
                                    elevation = 0.dp,
                                    isDark = isDark,
                                )
                                .pressScaleEffect(
                                    enabled = enabled,
                                    targetScale = 0.98f,
                                    interactionSource = itemInteraction,
                                )
                                .clickable(
                                    enabled = enabled,
                                    interactionSource = itemInteraction,
                                    indication = LocalIndication.current,
                                    role = Role.Button,
                                    onClick = { onRouteSelected(route) },
                                )
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.cast),
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = if (enabled) {
                                    accentColor
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                },
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = route.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = if (enabled) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                route.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
