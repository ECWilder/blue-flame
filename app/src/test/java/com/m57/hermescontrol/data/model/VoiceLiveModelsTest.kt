package com.m57.hermescontrol.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live-call trigger is gated on [VoiceLiveStatusResponse.activeLiveEngine]. These tests pin
 * the behaviour that changed: `chained` is now callable, because our own gateway serves it and
 * there is no vendor credential to wait for.
 */
class VoiceLiveModelsTest {
    private fun status(
        mode: String? = null,
        available: Boolean = false,
        engines: Map<String, LiveEngineStatus> = emptyMap(),
    ) = VoiceLiveStatusResponse(mode = mode, available = available, engines = engines)

    @Test
    fun `chained is not a vendor engine but is callable`() {
        assertFalse(VoiceLiveMode.CHAINED.isLiveEngine)
        assertTrue(VoiceLiveMode.CHAINED.isCallable)
    }

    @Test
    fun `a live engine is callable as a mode`() {
        assertTrue(VoiceLiveMode.GEMINI_LIVE.isCallable)
        assertTrue(VoiceLiveMode.GEMINI_LIVE.isLiveEngine)
    }

    @Test
    fun `a chained status offers the call`() {
        val live = status(mode = "chained").normalized()
        assertEquals(VoiceLiveMode.CHAINED, live.activeLiveEngine)
        assertTrue(live.hasAvailableLiveEngine)
    }

    @Test
    fun `an unavailable vendor engine still offers nothing`() {
        val live =
            status(
                mode = "gemini-live",
                engines = mapOf("gemini-live" to LiveEngineStatus(available = false)),
            ).normalized()
        assertNull(live.activeLiveEngine)
        assertFalse(live.hasAvailableLiveEngine)
    }

    @Test
    fun `an available vendor engine offers the call`() {
        val live =
            status(
                mode = "gemini-live",
                engines = mapOf("gemini-live" to LiveEngineStatus(available = true)),
            ).normalized()
        assertEquals(VoiceLiveMode.GEMINI_LIVE, live.activeLiveEngine)
    }

    @Test
    fun `a legacy payload with no engine still offers the call over chained`() {
        // Old gateways report top-level only. available=false used to mean "no call"; over our own
        // gateway that is now exactly the case chained serves.
        val live = status(available = false).normalized()
        assertEquals(VoiceLiveMode.CHAINED, live.activeLiveEngine)
    }

    @Test
    fun `an auto mode falls back through chained without a vendor`() {
        val live = status(mode = "auto", available = false).normalized()
        assertEquals(VoiceLiveMode.CHAINED, live.activeLiveEngine)
    }
}
