/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.net.Uri
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.music.R
import kotlinx.coroutines.delay

@Composable
fun SplashScreenAnimation(
    onAnimationFinished: () -> Unit
) {
    var isFinished by remember { mutableStateOf(false) }

    val handleFinish = rememberUpdatedState {
        if (!isFinished) {
            isFinished = true
            onAnimationFinished()
        }
    }

    LaunchedEffect(Unit) {
        delay(3800)
        handleFinish.value()
    }

    AnimatedVisibility(
        visible = !isFinished,
        exit = fadeOut(animationSpec = tween(300))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable { handleFinish.value() }
        ) {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        val videoUri = Uri.parse("android.resource://${context.packageName}/${R.raw.sargamanimation}")
                        setVideoURI(videoUri)
                        setOnCompletionListener {
                            handleFinish.value()
                        }
                        setOnErrorListener { _, _, _ ->
                            handleFinish.value()
                            true
                        }
                        start()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
