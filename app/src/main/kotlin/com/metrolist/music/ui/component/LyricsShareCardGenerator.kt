/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.graphics.withTranslation
import androidx.palette.graphics.Palette
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream

/**
 * Generates premium 9:16 (1080x1920) Liquid Glass story cards for Instagram Stories,
 * WhatsApp Status, and Telegram without blocking the main thread.
 */
object LyricsShareCardGenerator {
    private const val TAG = "LyricsShareCardGenerator"
    private const val CARD_WIDTH = 1080
    private const val CARD_HEIGHT = 1920
    private const val EMERALD_ACCENT = 0xFF00E676.toInt()
    private const val AQUA_ACCENT = 0xFF22D3EE.toInt()

    private val shareScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun generateAndShareLyricCard(
        context: Context,
        songTitle: String,
        artistName: String,
        lyricText: String,
        artworkUrl: String? = null,
        badgeLabel: String = "NOW PLAYING",
        footerLabel: String = "Shared via Sargam",
        chooserTitle: String = "Share Story Card",
    ) {
        val appContext = context.applicationContext
        val quoteOrNull = lyricText.trim().takeIf {
            it.isNotEmpty() && !it.equals(songTitle.trim(), ignoreCase = true)
        }
        shareScope.launch {
            try {
                val artworkBitmap = loadArtworkBitmap(appContext, artworkUrl)
                val bitmap = renderStoryCardBitmap(
                    songTitle = songTitle.ifBlank { "Sargam" },
                    artistName = artistName,
                    lyricQuote = quoteOrNull,
                    artwork = artworkBitmap,
                    badgeLabel = badgeLabel,
                    footerLabel = footerLabel,
                )

                val cacheDir = File(appContext.cacheDir, "shared_lyrics").apply { mkdirs() }
                pruneOldCards(cacheDir, keepCount = 5)
                val file = File(cacheDir, "sargam_story_card_${System.currentTimeMillis()}.png")
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                bitmap.recycle()
                if (artworkBitmap != null && !artworkBitmap.isRecycled) {
                    artworkBitmap.recycle()
                }

                val contentUri: Uri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.FileProvider",
                    file,
                )

                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                withContext(Dispatchers.Main) {
                    runCatching { context.startActivity(chooser) }
                        .onFailure { appContext.startActivity(chooser) }
                }
                Timber.tag(TAG).i("Story share card generated: %s", file.absolutePath)
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error generating story share card")
            }
        }
    }

    private suspend fun loadArtworkBitmap(
        context: Context,
        artworkUrl: String?,
    ): Bitmap? {
        val url = artworkUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val request = ImageRequest.Builder(context)
                .data(url)
                .size(720, 720)
                .allowHardware(false)
                .build()
            val drawable = context.imageLoader.execute(request).image ?: return null
            drawable.toBitmap(720, 720, Bitmap.Config.ARGB_8888)
        }.onFailure { err ->
            Timber.tag(TAG).w(err, "Failed loading artwork for story card")
        }.getOrNull()
    }

    private fun pruneOldCards(cacheDir: File, keepCount: Int) {
        runCatching {
            val files = cacheDir.listFiles { file ->
                file.isFile && file.name.endsWith(".png", ignoreCase = true)
            }?.sortedByDescending { it.lastModified() } ?: return
            files.drop(keepCount).forEach { stale ->
                stale.delete()
            }
        }
    }

    private fun renderStoryCardBitmap(
        songTitle: String,
        artistName: String,
        lyricQuote: String?,
        artwork: Bitmap?,
        badgeLabel: String,
        footerLabel: String,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val accentColor = artwork?.let { bmp ->
            runCatching {
                val palette = Palette.from(bmp).maximumColorCount(12).generate()
                palette.getVibrantColor(palette.getMutedColor(EMERALD_ACCENT))
            }.getOrDefault(EMERALD_ACCENT)
        } ?: EMERALD_ACCENT

        // Deep base gradient
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(),
                intArrayOf(0xFF071117.toInt(), 0xFF0E1D24.toInt(), 0xFF060B10.toInt()),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), basePaint)

        // Ambient radial glows
        val topGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                CARD_WIDTH * 0.25f, CARD_HEIGHT * 0.22f, CARD_WIDTH * 0.85f,
                intArrayOf(applyAlpha(accentColor, 0x70), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), topGlow)

        val bottomGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                CARD_WIDTH * 0.80f, CARD_HEIGHT * 0.78f, CARD_WIDTH * 0.75f,
                intArrayOf(applyAlpha(AQUA_ACCENT, 0x45), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), CARD_HEIGHT.toFloat(), bottomGlow)

        // Central Liquid Glass card
        val cardRect = RectF(96f, 260f, CARD_WIDTH - 96f, CARD_HEIGHT - 260f)
        val cardRadius = 64f
        val glassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                intArrayOf(0x30FFFFFF, 0x16FFFFFF, 0x22000000),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, glassFill)

        val rimStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                intArrayOf(0x99FFFFFF.toInt(), applyAlpha(EMERALD_ACCENT, 0x66), 0x33FFFFFF),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, rimStroke)

        // Badge pill
        val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = EMERALD_ACCENT
            textSize = 30f
            letterSpacing = 0.14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val badgeTextWidth = badgePaint.measureText(badgeLabel)
        val badgeRect = RectF(
            CARD_WIDTH / 2f - badgeTextWidth / 2f - 36f,
            cardRect.top + 64f,
            CARD_WIDTH / 2f + badgeTextWidth / 2f + 36f,
            cardRect.top + 132f,
        )
        canvas.drawRoundRect(
            badgeRect,
            34f,
            34f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = applyAlpha(EMERALD_ACCENT, 0x28) },
        )
        canvas.drawRoundRect(
            badgeRect,
            34f,
            34f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = applyAlpha(EMERALD_ACCENT, 0x80)
            },
        )
        canvas.drawText(badgeLabel, CARD_WIDTH / 2f, badgeRect.centerY() + 10f, badgePaint)

        // Rounded album art
        val artSize = 660f
        val artRect = RectF(
            CARD_WIDTH / 2f - artSize / 2f,
            badgeRect.bottom + 56f,
            CARD_WIDTH / 2f + artSize / 2f,
            badgeRect.bottom + 56f + artSize,
        )
        if (artwork != null) {
            val shader = BitmapShader(artwork, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val matrix = Matrix()
            val scale = maxOf(artRect.width() / artwork.width, artRect.height() / artwork.height)
            val dx = (artRect.width() - artwork.width * scale) * 0.5f + artRect.left
            val dy = (artRect.height() - artwork.height * scale) * 0.5f + artRect.top
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            shader.setLocalMatrix(matrix)
            canvas.drawRoundRect(artRect, 44f, 44f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
        } else {
            val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.shader = LinearGradient(
                    artRect.left, artRect.top, artRect.right, artRect.bottom,
                    intArrayOf(applyAlpha(EMERALD_ACCENT, 0x44), applyAlpha(AQUA_ACCENT, 0x33)),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(artRect, 44f, 44f, placeholderPaint)
        }
        canvas.drawRoundRect(
            artRect,
            44f,
            44f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = 0x55FFFFFF
            },
        )

        // Wrapped title
        val contentWidth = (cardRect.width() - 120f).toInt()
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 58f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleLayout = StaticLayout.Builder.obtain(songTitle, 0, songTitle.length, titlePaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        var cursorY = artRect.bottom + 56f
        canvas.withTranslation(CARD_WIDTH / 2f - contentWidth / 2f, cursorY) {
            titleLayout.draw(this)
        }
        cursorY += titleLayout.height + 20f

        // Artist subtitle
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFFFFF.toInt()
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val artistLayout = StaticLayout.Builder.obtain(artistName, 0, artistName.length, artistPaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        canvas.withTranslation(CARD_WIDTH / 2f - contentWidth / 2f, cursorY) {
            artistLayout.draw(this)
        }
        cursorY += artistLayout.height + 36f

        // Optional lyric quote
        if (!lyricQuote.isNullOrBlank()) {
            val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = EMERALD_ACCENT
                textSize = 40f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
            }
            val quoted = "\"$lyricQuote\""
            val quoteLayout = StaticLayout.Builder.obtain(quoted, 0, quoted.length, quotePaint, contentWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(3)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .build()
            canvas.withTranslation(CARD_WIDTH / 2f - contentWidth / 2f, cursorY) {
                quoteLayout.draw(this)
            }
        }

        // Decorative subtle waveform bar near bottom of card
        val barHeights = floatArrayOf(18f, 34f, 54f, 28f, 64f, 40f, 50f, 22f, 38f, 16f)
        val barWidth = 10f
        val barGap = 14f
        val totalWaveWidth = barHeights.size * barWidth + (barHeights.size - 1) * barGap
        var barX = CARD_WIDTH / 2f - totalWaveWidth / 2f
        val waveCenterY = cardRect.bottom - 88f
        val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                barX, waveCenterY, barX + totalWaveWidth, waveCenterY,
                intArrayOf(EMERALD_ACCENT, AQUA_ACCENT),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        barHeights.forEach { h ->
            canvas.drawRoundRect(
                RectF(barX, waveCenterY - h / 2f, barX + barWidth, waveCenterY + h / 2f),
                barWidth / 2f,
                barWidth / 2f,
                wavePaint,
            )
            barX += barWidth + barGap
        }

        // Footer branding
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xAAFFFFFF.toInt()
            textSize = 32f
            letterSpacing = 0.04f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        canvas.drawText(footerLabel, CARD_WIDTH / 2f, CARD_HEIGHT - 130f, brandPaint)

        return bitmap
    }

    private fun applyAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
