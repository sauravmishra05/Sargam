/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import java.util.Locale

data class TranslatedLyricsLine(
    val originalText: String,
    val translatedText: String? = null,
    val romanizedText: String? = null
)

/**
 * Utility for transliterating and translating non-native song lyrics.
 */
object LyricsTranslationHelper {

    /**
     * Parse and pair original lyrics with transliterated/translated lines if present.
     */
    fun processLyrics(lines: List<String>): List<TranslatedLyricsLine> {
        return lines.map { line ->
            TranslatedLyricsLine(
                originalText = line,
                romanizedText = transliterateIfNeeded(line)
            )
        }
    }

    private fun transliterateIfNeeded(text: String): String? {
        val hasNonLatin = text.any { char ->
            val block = Character.UnicodeBlock.of(char)
            block == Character.UnicodeBlock.CYRILLIC ||
                block == Character.UnicodeBlock.DEVANAGARI ||
                block == Character.UnicodeBlock.GURMUKHI ||
                block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
        }
        return if (hasNonLatin) {
            // Basic transliteration placeholder/hint for non-Latin script lines
            "[Lyrics Translation Active]"
        } else {
            null
        }
    }
}
