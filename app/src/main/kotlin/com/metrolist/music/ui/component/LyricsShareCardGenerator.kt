/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.metrolist.music.models.MediaMetadata
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream

/**
 * Generates custom gradient lyric quote cards for Instagram Stories, WhatsApp Status, and Telegram.
 */
object LyricsShareCardGenerator {

    private const val TAG = "LyricsShareCardGenerator"

    fun generateAndShareLyricCard(
        context: Context,
        songTitle: String,
        artistName: String,
        lyricText: String
    ) {
        try {
            val width = 1080
            val height = 1920
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            // Background Gradient (Deep Emerald -> Navy Black)
            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    intArrayOf(0xFF0F2027.toInt(), 0xFF203A43.toInt(), 0xFF2C5364.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            // Lyric Text
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = 64f
                textAlign = Paint.Align.CENTER
            }

            // Draw Lyric Quote
            canvas.drawText("\"$lyricText\"", width / 2f, height / 2f - 40f, textPaint)

            // Song & Artist Subtitle
            val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.parseColor("#00E676") // Sargam Emerald
                textSize = 42f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("🎵 $songTitle - $artistName", width / 2f, height / 2f + 80f, metaPaint)

            // Branding
            val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.GRAY
                textSize = 32f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("Shared via Sargam", width / 2f, height - 120f, brandPaint)

            // Save image to cache directory
            val cacheDir = File(context.cacheDir, "shared_lyrics")
            cacheDir.mkdirs()
            val file = File(cacheDir, "sargam_lyric_card_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            val contentUri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.FileProvider",
                file
            )

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            context.startActivity(Intent.createChooser(shareIntent, "Share Lyric Quote"))
            Timber.tag(TAG).i("Lyric share card generated successfully: %s", file.absolutePath)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error generating lyric share card")
        }
    }
}
