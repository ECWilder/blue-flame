package com.m57.hermescontrol.voice.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The utterance boundary is the difference between "you can talk to it" and "it interrupts you
 * constantly", so the rule is tested rather than tuned by hand inside the transport.
 */
class UtteranceAssemblerTest {
    private fun assembler() = UtteranceAssembler(silenceMs = 600, minSpeechMs = 200, frameMs = 100)

    @Test
    fun `speech then enough silence closes an utterance`() {
        val a = assembler()
        a.accept(0.30f)
        a.accept(0.25f)
        assertNull(a.poll())
        repeat(5) { a.accept(0.01f) }
        assertNull(a.poll())
        a.accept(0.01f)
        assertEquals(UtteranceEnded.Spoken, a.poll())
    }

    @Test
    fun `a blip under the minimum speech time is discarded`() {
        val a = assembler()
        a.accept(0.30f)
        repeat(6) { a.accept(0.01f) }
        assertEquals(UtteranceEnded.TooShort, a.poll())
    }

    @Test
    fun `speech resuming before the window closes continues the utterance`() {
        val a = assembler()
        a.accept(0.30f)
        repeat(3) { a.accept(0.01f) }
        a.accept(0.30f)
        repeat(6) { a.accept(0.01f) }
        assertEquals(UtteranceEnded.Spoken, a.poll())
    }

    @Test
    fun `lead-in silence ends nothing`() {
        val a = assembler()
        repeat(10) { a.accept(0.01f) }
        assertNull(a.poll())
    }

    @Test
    fun `poll clears so the next utterance starts clean`() {
        val a = assembler()
        // Two speech frames = 200ms, which is exactly the minimum. One frame is 100ms and is
        // correctly discarded as TooShort, so a single frame here would be testing the wrong thing.
        a.accept(0.30f)
        a.accept(0.30f)
        repeat(6) { a.accept(0.01f) }
        assertEquals(UtteranceEnded.Spoken, a.poll())
        assertNull(a.poll())
        a.accept(0.30f)
        a.accept(0.30f)
        repeat(6) { a.accept(0.01f) }
        assertEquals(UtteranceEnded.Spoken, a.poll())
    }
}
