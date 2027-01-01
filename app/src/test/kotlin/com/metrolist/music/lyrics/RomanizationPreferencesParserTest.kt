package com.metrolist.music.lyrics

import com.metrolist.music.ui.screens.settings.defaultList
import com.metrolist.music.ui.screens.settings.parseRomanizePreferences
import com.metrolist.music.ui.screens.settings.resolveRomanizePreferencesWithDefaults
import org.junit.Assert.assertEquals
import org.junit.Test

class RomanizationPreferencesParserTest {
    @Test
    fun `empty and whitespace-only strings return defaultList`() {
        assertEquals(defaultList, parseRomanizePreferences(""))
        assertEquals(defaultList, parseRomanizePreferences("   \t\n "))
        assertEquals(defaultList, resolveRomanizePreferencesWithDefaults(""))
        assertEquals(defaultList, resolveRomanizePreferencesWithDefaults("   "))
    }

    @Test
    fun `valid preference string parses accurately in order`() {
        val parsed = parseRomanizePreferences("Japanese:true,Korean:false,Hindi:true")
        assertEquals(
            listOf("Japanese" to true, "Korean" to false, "Hindi" to true),
            parsed,
        )
    }

    @Test
    fun `trailing and repeated commas skip empty entries safely`() {
        val parsed = parseRomanizePreferences("Japanese:true,,Korean:false,,,")
        assertEquals(
            listOf("Japanese" to true, "Korean" to false),
            parsed,
        )
    }

    @Test
    fun `missing and multiple colons are rejected safely`() {
        val parsed = parseRomanizePreferences("Japanese,Korean:true:extra,Hindi:true")
        assertEquals(listOf("Hindi" to true), parsed)
    }

    @Test
    fun `blank language names are rejected safely`() {
        val parsed = parseRomanizePreferences(":true,   :false,Korean:false")
        assertEquals(listOf("Korean" to false), parsed)
    }

    @Test
    fun `invalid boolean values are rejected safely`() {
        val parsed = parseRomanizePreferences("Japanese:yes,Korean:1,Chinese:,Hindi:false")
        assertEquals(listOf("Hindi" to false), parsed)
    }

    @Test
    fun `fully corrupted string falls back to defaultList`() {
        assertEquals(defaultList, parseRomanizePreferences("corrupted,no-colon,:true,a:b:c,lang:maybe"))
        assertEquals(defaultList, resolveRomanizePreferencesWithDefaults("corrupted,no-colon,:true,a:b:c,lang:maybe"))
    }

    @Test
    fun `case-insensitive booleans and surrounding whitespace are accepted`() {
        val parsed = parseRomanizePreferences(" Japanese : TRUE , Korean : False , Chinese : tRuE ")
        assertEquals(
            listOf("Japanese" to true, "Korean" to false, "Chinese" to true),
            parsed,
        )
    }

    @Test
    fun `resolveRomanizePreferencesWithDefaults overlays saved values onto defaultList`() {
        val resolved = resolveRomanizePreferencesWithDefaults("Korean:false,corrupted,Japanese:invalid,Russian:false")
        val resolvedMap = resolved.toMap()

        assertEquals(defaultList.map { it.first }, resolved.map { it.first })
        assertEquals(false, resolvedMap["Korean"])
        assertEquals(false, resolvedMap["Russian"])
        // Unspecified or malformed entries retain their defaults from defaultList.
        assertEquals(true, resolvedMap["Japanese"])
        assertEquals(true, resolvedMap["Hindi"])
    }
}
