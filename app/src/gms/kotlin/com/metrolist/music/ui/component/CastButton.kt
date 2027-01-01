/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.EnableGoogleCastKey
import com.metrolist.music.ui.theme.SargamEmeraldAccent
import com.metrolist.music.ui.theme.pressScaleEffect
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.delay
import timber.log.Timber

/**
 * A Composable Google Cast button that opens a reactive Liquid Glass device picker dialog.
 */
@Composable
fun CastButton(
    modifier: Modifier = Modifier,
    tintColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val context = LocalContext.current
    val playerConnection = LocalPlayerConnection.current

    var castAvailable by remember { mutableStateOf(false) }
    var mediaRouter by remember { mutableStateOf<MediaRouter?>(null) }
    var routeSelector by remember { mutableStateOf<MediaRouteSelector?>(null) }
    var availableRoutes by remember { mutableStateOf<List<MediaRouter.RouteInfo>>(emptyList()) }
    var showCastDialog by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var scanTrigger by remember { mutableIntStateOf(0) }

    val (enableGoogleCast) = rememberPreference(
        key = EnableGoogleCastKey,
        defaultValue = true,
    )

    val castHandler = remember(playerConnection, enableGoogleCast) {
        if (!enableGoogleCast) {
            null
        } else {
            runCatching { playerConnection?.service?.castConnectionHandler }.getOrNull()
        }
    }

    val isCasting by castHandler?.isCasting?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) }
    val isConnecting by castHandler?.isConnecting?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) }
    val castDeviceName by castHandler?.castDeviceName?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) }
    val connectionError by castHandler?.connectionError?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) }
    val currentMetadata by playerConnection?.mediaMetadata?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) }

    // Initialize Cast SDK / MediaRouter and disconnect if disabled while casting
    LaunchedEffect(enableGoogleCast, castHandler) {
        if (!enableGoogleCast) {
            if (isCasting || isConnecting) {
                runCatching { playerConnection?.service?.castConnectionHandler?.disconnect() }
            }
            showCastDialog = false
            castAvailable = false
            mediaRouter = null
            routeSelector = null
            availableRoutes = emptyList()
            return@LaunchedEffect
        }
        try {
            val appContext = context.applicationContext
            CastContext.getSharedInstance(appContext)
            mediaRouter = MediaRouter.getInstance(appContext)
            routeSelector = MediaRouteSelector.Builder()
                .addControlCategory(
                    CastMediaControlIntent.categoryForCast(
                        CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID,
                    ),
                )
                .build()
            castHandler?.initialize()
            castAvailable = true
        } catch (e: Exception) {
            Timber.d("Cast not available: ${e.message}")
            castAvailable = false
        }
    }

    // Use passive discovery normally and active scanning only while the Cast picker dialog is open
    DisposableEffect(mediaRouter, routeSelector, showCastDialog, scanTrigger) {
        val router = mediaRouter
        val selector = routeSelector
        val callback = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
                updateRoutes(router, selector) { availableRoutes = it }
            }

            override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
                updateRoutes(router, selector) { availableRoutes = it }
            }

            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
                updateRoutes(router, selector) { availableRoutes = it }
            }

            override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
                updateRoutes(router, selector) { availableRoutes = it }
            }

            override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
                updateRoutes(router, selector) { availableRoutes = it }
            }
        }

        if (router != null && selector != null) {
            val flags = if (showCastDialog) {
                MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
            } else {
                MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY
            }
            router.addCallback(selector, callback, flags)
            updateRoutes(router, selector) { availableRoutes = it }
        }

        onDispose {
            router?.removeCallback(callback)
        }
    }

    // Show a bounded scanning indicator when opening the picker or retrying a scan
    LaunchedEffect(showCastDialog, scanTrigger) {
        if (!showCastDialog) {
            isScanning = false
            return@LaunchedEffect
        }
        isScanning = true
        delay(SCAN_INDICATOR_MS)
        isScanning = false
    }

    if (enableGoogleCast && castAvailable) {
        val buttonInteraction = remember { MutableInteractionSource() }
        val activeTint = SargamEmeraldAccent

        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier.size(48.dp),
        ) {
            // Subtle radial scrim for contrast over bright album artwork
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.45f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .pressScaleEffect(
                        targetScale = 0.90f,
                        interactionSource = buttonInteraction,
                    )
                    .clickable(
                        interactionSource = buttonInteraction,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = {
                            castHandler?.clearConnectionError()
                            castHandler?.initialize()
                            updateRoutes(mediaRouter, routeSelector) { availableRoutes = it }
                            scanTrigger++
                            showCastDialog = true
                        },
                    ),
            ) {
                Image(
                    painter = painterResource(
                        if (isCasting) R.drawable.cast_connected else R.drawable.cast,
                    ),
                    contentDescription = stringResource(
                        if (isCasting) R.string.cast_stop_casting else R.string.google_cast,
                    ),
                    colorFilter = ColorFilter.tint(
                        if (isCasting) activeTint else tintColor,
                    ),
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        if (showCastDialog) {
            val currentRoute = if (isCasting) {
                mediaRouter?.routes?.find { route ->
                    routeSelector?.let { selector ->
                        route.matchesSelector(selector) && route.isSelected
                    } == true
                }
            } else {
                null
            }

            // Use Dialog + SargamGlassDialogSurface (matching Sleep Timer / app dialogs)
            // instead of ModalBottomSheet, which stayed hidden behind an empty scrim on device.
            Dialog(
                onDismissRequest = {
                    showCastDialog = false
                    castHandler?.clearConnectionError()
                },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                SargamGlassDialogSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                ) {
                    CastPickerSheet(
                        routes = availableRoutes,
                        isConnecting = isConnecting,
                        isCasting = isCasting,
                        connectedDeviceName = currentRoute?.name ?: castDeviceName,
                        currentlyConnectedRoute = currentRoute,
                        isScanning = isScanning,
                        hasActiveMedia = currentMetadata != null,
                        connectionError = connectionError,
                        castServiceUnavailable = castHandler == null,
                        onRouteSelected = { route ->
                            castHandler?.connectToRoute(route)
                        },
                        onDisconnect = {
                            castHandler?.disconnect()
                            if (!isConnecting) {
                                showCastDialog = false
                            }
                        },
                        onRetryScan = {
                            castHandler?.clearConnectionError()
                            castHandler?.initialize()
                            updateRoutes(mediaRouter, routeSelector) { availableRoutes = it }
                            scanTrigger++
                        },
                        onDismissError = {
                            castHandler?.clearConnectionError()
                        },
                        onClose = {
                            showCastDialog = false
                            castHandler?.clearConnectionError()
                        },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                    )
                }
            }
        }
    }
}

private const val SCAN_INDICATOR_MS = 4_000L

private fun updateRoutes(
    router: MediaRouter?,
    selector: MediaRouteSelector?,
    onUpdate: (List<MediaRouter.RouteInfo>) -> Unit,
) {
    if (router == null || selector == null) {
        onUpdate(emptyList())
        return
    }
    val routes = router.routes.filter { route ->
        route.matchesSelector(selector) && !route.isDefault
    }
    onUpdate(routes)
}
