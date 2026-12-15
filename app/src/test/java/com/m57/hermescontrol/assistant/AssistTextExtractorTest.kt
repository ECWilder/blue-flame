package com.m57.hermescontrol.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistTextExtractorTest {
    @Test
    fun extractIsEmptyWithoutAStructure() {
        assertEquals("", AssistTextExtractor.extract(null))
    }

    @Test
    fun joinLinesSeparatesWithNewlines() {
        assertEquals("Settings\nBattery 83%", AssistTextExtractor.joinLines(listOf("Settings", "Battery 83%")))
    }

    @Test
    fun joinLinesDropsBlanksAndConsecutiveDuplicates() {
        val joined = AssistTextExtractor.joinLines(listOf("Settings", "  ", "Settings", "Battery", "Battery"))
        assertEquals("Settings\nBattery", joined)
    }

    @Test
    fun joinLinesKeepsNonConsecutiveRepeats() {
        assertEquals("a\nb\na", AssistTextExtractor.joinLines(listOf("a", "b", "a")))
    }

    @Test
    fun joinLinesNeverExceedsTheCap() {
        // Distinct lines on purpose. Identical ones get deduped by the rule above, so a
        // repeat-100-times input collapses to one line and the cap is never exercised —
        // which is precisely how this test was wrong the first time it was written.
        val lines = (1..100).map { it.toString().padStart(100, 'x') }
        val joined = AssistTextExtractor.joinLines(lines, maxChars = 250)
        assertTrue(joined.length <= 250)
        assertEquals(2, joined.lines().size)
    }

    @Test
    fun passwordFieldsAreSensitive() {
        assertTrue(AssistTextExtractor.isSensitive(arrayOf("password")))
        assertTrue(AssistTextExtractor.isSensitive(arrayOf("username", "password")))
        assertFalse(AssistTextExtractor.isSensitive(arrayOf("username")))
        assertFalse(AssistTextExtractor.isSensitive(emptyArray()))
        assertFalse(AssistTextExtractor.isSensitive(null))
    }

    @Test
    fun promptBlockQuotesEveryLine() {
        val block = AssistTextExtractor.asPromptBlock("Settings\nBattery 83%")
        assertEquals(
            "> Screen context, captured when I was invoked:\n> Settings\n> Battery 83%\n\n",
            block,
        )
    }

    @Test
    fun promptBlockNamesTheSourcePackage() {
        val block = AssistTextExtractor.asPromptBlock("Settings", "com.android.settings")
        assertTrue(block.startsWith("> Screen context (com.android.settings), captured when I was invoked:"))
    }

    @Test
    fun promptBlockIsEmptyForBlankCapture() {
        assertEquals("", AssistTextExtractor.asPromptBlock(""))
        assertEquals("", AssistTextExtractor.asPromptBlock("   \n  "))
    }
}
