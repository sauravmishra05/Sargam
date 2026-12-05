package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageDetectorTest {

    @Test
    fun `detectLanguage returns null for genre and dance style terms without explicit language names`() {
        assertNull(LanguageDetector.detectLanguage("Make a bhangra playlist"))
        assertNull(LanguageDetector.detectLanguage("Make a ragni playlist"))
        assertNull(LanguageDetector.detectLanguage("रागनी playlist"))
        assertNull(LanguageDetector.detectLanguage("Make a lavani playlist"))
        assertNull(LanguageDetector.detectLanguage("Make a garba playlist"))
        assertNull(LanguageDetector.detectLanguage("Create a ghazal playlist"))
        assertNull(LanguageDetector.detectLanguage("Create a shayari playlist"))
        assertNull(LanguageDetector.detectLanguage("غزل playlist"))
        assertNull(LanguageDetector.detectLanguage("شاعری playlist"))
        assertNull(LanguageDetector.detectLanguage("Romantic Bollywood songs"))
        assertNull(LanguageDetector.detectLanguage("Make a kuthu playlist"))
        assertNull(LanguageDetector.detectLanguage("Rabindra Sangeet collection"))
    }

    @Test
    fun `detectLanguage detects explicit language names paired with genre terms`() {
        assertEquals("Punjabi", LanguageDetector.detectLanguage("Punjabi bhangra songs"))
        assertEquals("Haryanvi", LanguageDetector.detectLanguage("Haryanvi ragni songs"))
        assertEquals("Haryanvi", LanguageDetector.detectLanguage("हरियाणवी रागनी songs"))
        assertEquals("Marathi", LanguageDetector.detectLanguage("Marathi lavani songs"))
        assertEquals("Gujarati", LanguageDetector.detectLanguage("Gujarati garba songs"))
        assertEquals("Hindi", LanguageDetector.detectLanguage("Hindi ghazal songs"))
        assertEquals("Urdu", LanguageDetector.detectLanguage("Urdu ghazal songs"))
        assertEquals("Urdu", LanguageDetector.detectLanguage("اردو غزلیں"))
        assertEquals("Tamil", LanguageDetector.detectLanguage("Tamil kuthu songs"))
        assertEquals("Bengali", LanguageDetector.detectLanguage("Bengali Rabindra Sangeet"))
    }

    @Test
    fun `detectLanguage detects Romanized Hindi requests`() {
        assertEquals("Hindi", LanguageDetector.detectLanguage("Hindi mein romantic songs"))
        assertEquals("Hindi", LanguageDetector.detectLanguage("HINDI MEIN SONGS"))
    }

    @Test
    fun `detectLanguage detects Romanized Bhojpuri requests`() {
        assertEquals("Bhojpuri", LanguageDetector.detectLanguage("Bhojpuri sad songs"))
        assertEquals("Bhojpuri", LanguageDetector.detectLanguage("bhojpuri gane"))
    }

    @Test
    fun `detectLanguage detects Romanized Punjabi requests`() {
        assertEquals("Punjabi", LanguageDetector.detectLanguage("Punjabi party hits"))
    }

    @Test
    fun `detectLanguage detects Romanized Haryanvi requests`() {
        assertEquals("Haryanvi", LanguageDetector.detectLanguage("Haryanvi ragni songs"))
        assertEquals("Haryanvi", LanguageDetector.detectLanguage("Haryanvi dance mix"))
    }

    @Test
    fun `detectLanguage detects Romanized Bengali requests`() {
        assertEquals("Bengali", LanguageDetector.detectLanguage("Bangla romantic songs"))
    }

    @Test
    fun `detectLanguage detects Romanized Tamil requests`() {
        assertEquals("Tamil", LanguageDetector.detectLanguage("Tamil kuthu hits"))
    }

    @Test
    fun `detectLanguage detects Romanized Telugu requests`() {
        assertEquals("Telugu", LanguageDetector.detectLanguage("Telugu mass beats"))
    }

    @Test
    fun `detectLanguage detects Romanized Marathi requests`() {
        assertEquals("Marathi", LanguageDetector.detectLanguage("Marathi lavani songs"))
    }

    @Test
    fun `detectLanguage detects Romanized Gujarati requests`() {
        assertEquals("Gujarati", LanguageDetector.detectLanguage("Gujarati garba songs"))
    }

    @Test
    fun `detectLanguage detects Romanized Urdu requests`() {
        assertEquals("Urdu", LanguageDetector.detectLanguage("Urdu ghazal songs"))
    }

    @Test
    fun `detectLanguage detects Native Gurmukhi script`() {
        assertEquals("Punjabi", LanguageDetector.detectLanguage("ਪੰਜਾਬੀ ਗਾਣੇ"))
    }

    @Test
    fun `detectLanguage detects Native Bengali script`() {
        assertEquals("Bengali", LanguageDetector.detectLanguage("বাংলা গান"))
    }

    @Test
    fun `detectLanguage detects Native Tamil script`() {
        assertEquals("Tamil", LanguageDetector.detectLanguage("தமிழ் பாடல்கள்"))
    }

    @Test
    fun `detectLanguage detects Native Telugu script`() {
        assertEquals("Telugu", LanguageDetector.detectLanguage("తెలుగు పాటలు"))
    }

    @Test
    fun `detectLanguage detects Native Gujarati script`() {
        assertEquals("Gujarati", LanguageDetector.detectLanguage("ગુજરાતી ગીતો"))
        assertEquals("Gujarati", LanguageDetector.detectLanguage("ગુજરાતી ગરબા"))
    }

    @Test
    fun `detectLanguage detects Native Devanagari Bhojpuri`() {
        assertEquals("Bhojpuri", LanguageDetector.detectLanguage("भोजपुरी छठ पूजा गीत"))
    }

    @Test
    fun `detectLanguage detects Native Devanagari Haryanvi`() {
        assertEquals("Haryanvi", LanguageDetector.detectLanguage("हरियाणवी रागनी"))
    }

    @Test
    fun `detectLanguage detects Native Devanagari Marathi`() {
        assertEquals("Marathi", LanguageDetector.detectLanguage("मराठी गाणी"))
        assertEquals("Marathi", LanguageDetector.detectLanguage("मराठी लावणी"))
    }

    @Test
    fun `detectLanguage handles Urdu specific script and rejects generic Arabic`() {
        assertEquals("Urdu", LanguageDetector.detectLanguage("اردو غزلیں"))
        assertNull("Generic Arabic script without Urdu features returns null", LanguageDetector.detectLanguage("السلام عليكم"))
    }

    @Test
    fun `detectLanguage handles mixed script matching for same language`() {
        assertEquals("Bhojpuri", LanguageDetector.detectLanguage("Bhojpuri भोजपुरी songs"))
        assertEquals("Marathi", LanguageDetector.detectLanguage("Marathi मराठी songs"))
        assertEquals("Punjabi", LanguageDetector.detectLanguage("Punjabi ਪੰਜਾਬੀ songs"))
        assertEquals("Hindi", LanguageDetector.detectLanguage("Hindi हिंदी songs"))
    }

    @Test
    fun `detectLanguage returns null for Romanized language conflicts`() {
        assertNull(LanguageDetector.detectLanguage("Punjabi Hindi songs"))
        assertNull(LanguageDetector.detectLanguage("Bhojpuri Punjabi party songs"))
        assertNull(LanguageDetector.detectLanguage("Hindi English romantic songs"))
        assertNull(LanguageDetector.detectLanguage("Marathi Gujarati songs"))
        assertNull(LanguageDetector.detectLanguage("Bengali Tamil songs"))
        assertNull(LanguageDetector.detectLanguage("Punjabi language हिंदी गाने"))
    }

    @Test
    fun `detectLanguage returns null for Native script conflicts`() {
        assertNull(LanguageDetector.detectLanguage("ਪੰਜਾਬੀ বাংলা"))
        assertNull(LanguageDetector.detectLanguage("ગુજરાતી தமிழ்"))
        assertNull(LanguageDetector.detectLanguage("हिंदी भोजपुरी गानें"))
        assertNull(LanguageDetector.detectLanguage("मराठी हरियाणवी गानें"))
    }

    @Test
    fun `detectLanguage returns null for ambiguous Devanagari input`() {
        assertNull(LanguageDetector.detectLanguage("गाने पसंद हैं"))
    }

    @Test
    fun `detectLanguage returns null for ordinary English prompts without explicit English keyword`() {
        assertNull(LanguageDetector.detectLanguage("Make a romantic playlist"))
        assertEquals("English", LanguageDetector.detectLanguage("English romantic songs"))
    }

    @Test
    fun `detectLanguage prevents false-positive partial word matches`() {
        assertNull(LanguageDetector.detectLanguage("bhopal city playlist"))
    }

    @Test
    fun `detectLanguage handles empty and whitespace-only prompts`() {
        assertNull(LanguageDetector.detectLanguage(""))
        assertNull(LanguageDetector.detectLanguage("   "))
    }

    @Test
    fun `detectLanguage validates and enforces explicit language selection`() {
        assertEquals("Bhojpuri", LanguageDetector.detectLanguage("party mix", explicitLanguage = "bhojpuri "))
        assertNull("Unsupported explicit language returns null", LanguageDetector.detectLanguage("party mix", explicitLanguage = "Klingon"))
        assertEquals("Bhojpuri", LanguageDetector.detectLanguage("Hindi songs", explicitLanguage = "Bhojpuri"))
    }
}
