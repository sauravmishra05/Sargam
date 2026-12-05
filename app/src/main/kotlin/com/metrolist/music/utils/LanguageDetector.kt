/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import java.util.Locale

object LanguageDetector {

    val SUPPORTED_LANGUAGES = mapOf(
        "hindi" to "Hindi",
        "bhojpuri" to "Bhojpuri",
        "punjabi" to "Punjabi",
        "haryanvi" to "Haryanvi",
        "english" to "English",
        "bengali" to "Bengali",
        "bangla" to "Bengali",
        "tamil" to "Tamil",
        "telugu" to "Telugu",
        "marathi" to "Marathi",
        "gujarati" to "Gujarati",
        "urdu" to "Urdu"
    )

    private val GURMUKHI_REGEX = Regex("""[\u0A00-\u0A7F]""")
    private val BENGALI_REGEX = Regex("""[\u0980-\u09FF]""")
    private val TAMIL_REGEX = Regex("""[\u0B80-\u0BFF]""")
    private val TELUGU_REGEX = Regex("""[\u0C00-\u0C7F]""")
    private val GUJARATI_REGEX = Regex("""[\u0A80-\u0AFF]""")
    private val ARABIC_SCRIPT_REGEX = Regex("""[\u0600-\u06FF]""")
    private val URDU_CHARACTER_REGEX = Regex("""[\u0679\u0686\u0691\u06BA\u06D2\u06BE\u06C1\u067E\u06AF\u0698]""")
    private val DEVANAGARI_REGEX = Regex("""[\u0900-\u097F]""")

    /**
     * Detects language deterministically based on explicit override, native script,
     * regional Devanagari keywords, and Romanized word boundaries.
     */
    fun detectLanguage(prompt: String, explicitLanguage: String? = null): String? {
        // Priority 1: Explicit user selection
        if (!explicitLanguage.isNullOrBlank()) {
            val key = explicitLanguage.trim().lowercase(Locale.US)
            return SUPPORTED_LANGUAGES[key] // Returns canonical name if valid, or null if unsupported
        }

        if (prompt.isBlank()) return null
        val lower = prompt.lowercase(Locale.US)

        val detectedLanguages = mutableSetOf<String>()

        // Priority 2: Distinct Native Script Blocks (Independent Checks)
        if (GURMUKHI_REGEX.containsMatchIn(prompt)) detectedLanguages.add("Punjabi")
        if (BENGALI_REGEX.containsMatchIn(prompt)) detectedLanguages.add("Bengali")
        if (TAMIL_REGEX.containsMatchIn(prompt)) detectedLanguages.add("Tamil")
        if (TELUGU_REGEX.containsMatchIn(prompt)) detectedLanguages.add("Telugu")
        if (GUJARATI_REGEX.containsMatchIn(prompt)) detectedLanguages.add("Gujarati")
        if (ARABIC_SCRIPT_REGEX.containsMatchIn(prompt)) {
            if (URDU_CHARACTER_REGEX.containsMatchIn(prompt) || prompt.contains("اردو")) {
                detectedLanguages.add("Urdu")
            }
        }

        // Priority 3: Devanagari Regional Keywords (Independent Checks)
        if (DEVANAGARI_REGEX.containsMatchIn(prompt)) {
            if (prompt.contains("भोजपुरी") || prompt.contains("छठ")) detectedLanguages.add("Bhojpuri")
            if (prompt.contains("हरियाणवी")) detectedLanguages.add("Haryanvi")
            if (prompt.contains("मराठी") || prompt.contains("नावणी") || prompt.contains("लावणी") || prompt.contains("गाणी")) detectedLanguages.add("Marathi")
            if (prompt.contains("हिंदी")) detectedLanguages.add("Hindi")
        }

        // Priority 4: Word-Boundary Aware Explicit Romanized Language Names and Phrases (Independent Checks)
        if (containsWord(lower, "bhojpuri")) detectedLanguages.add("Bhojpuri")
        if (containsWord(lower, "haryanvi")) detectedLanguages.add("Haryanvi")
        if (containsWord(lower, "punjabi")) detectedLanguages.add("Punjabi")
        if (containsWord(lower, "marathi")) detectedLanguages.add("Marathi")
        if (containsWord(lower, "gujarati")) detectedLanguages.add("Gujarati")
        if (containsWord(lower, "bengali") || containsWord(lower, "bangla")) detectedLanguages.add("Bengali")
        if (containsWord(lower, "tamil")) detectedLanguages.add("Tamil")
        if (containsWord(lower, "telugu")) detectedLanguages.add("Telugu")
        if (containsWord(lower, "urdu")) detectedLanguages.add("Urdu")
        if (containsWord(lower, "hindi") || lower.contains("hindi mein")) detectedLanguages.add("Hindi")
        if (containsWord(lower, "english") || lower.contains("songs in english") || lower.contains("english songs")) detectedLanguages.add("English")

        // Conflict check: If multiple conflicting languages are detected, return null
        if (detectedLanguages.size > 1) {
            return null
        }

        return detectedLanguages.firstOrNull()
    }

    private fun containsWord(text: String, word: String): Boolean {
        return Regex("""\b${Regex.escape(word)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }
}
