/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:Suppress("LocalVariableName")

package com.metrolist.music.ui.utils

import java.net.URI
import kotlin.math.roundToInt

fun String.resize(
    width: Int? = null,
    height: Int? = null,
): String {
    if (width == null && height == null) return this

    val uri = try {
        URI(this)
    } catch (_: Exception) {
        return this
    }

    if (uri.scheme != "https") return this
    val host = uri.host?.lowercase() ?: return this

    val isGoogleCdn = host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") ||
            host == "ggpht.com" || host.endsWith(".ggpht.com")

    val isYtImg = host == "i.ytimg.com" || host == "ytimg.com" || host.endsWith(".ytimg.com")

    if (!isGoogleCdn && !isYtImg) return this

    if (isGoogleCdn) {
        // Handle =wW-hH size parameters
        "=w(\\d+)-h(\\d+)([^?#]*)".toRegex().find(this)?.let { match ->
            val W = match.groupValues[1].toIntOrNull() ?: return this
            val H = match.groupValues[2].toIntOrNull() ?: return this
            if (W <= 0 || H <= 0) return this

            val suffix = match.groupValues[3]
            var w = width?.coerceIn(1, 16384)
            var h = height?.coerceIn(1, 16384)

            if (w != null && h == null) {
                h = ((w.toDouble() / W) * H).roundToInt().coerceIn(1, 16384)
            }
            if (w == null && h != null) {
                w = ((h.toDouble() / H) * W).roundToInt().coerceIn(1, 16384)
            }

            val formatSuffix = if (suffix.isNotEmpty()) suffix else "-l90-rj"
            return this.replaceRange(match.range, "=w$w-h$h$formatSuffix")
        }

        // Handle =sS size parameters
        "=s(\\d+)([^?#]*)".toRegex().find(this)?.let { match ->
            val s = match.groupValues[1].toIntOrNull() ?: return this
            val extra = match.groupValues[2]

            return if (width != null && height != null) {
                val w = width.coerceIn(1, 16384)
                val h = height.coerceIn(1, 16384)
                this.replaceRange(match.range, "=w$w-h$h-p-l90-rj")
            } else {
                val size = (width ?: height ?: s).coerceIn(1, 16384)
                this.replaceRange(match.range, "=s$size$extra")
            }
        }
    }

    if (isYtImg) {
        if ((width ?: 0) >= 500 || (height ?: 0) >= 500) {
            return this.replace("/hqdefault.jpg", "/maxresdefault.jpg")
                .replace("/sddefault.jpg", "/maxresdefault.jpg")
                .replace("/mqdefault.jpg", "/maxresdefault.jpg")
                .replace("/default.jpg", "/maxresdefault.jpg")
        }
    }

    return this
}
