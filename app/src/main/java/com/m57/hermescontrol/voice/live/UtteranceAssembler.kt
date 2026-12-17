package com.m57.hermescontrol.voice.live

/** How an utterance ended, if it ended at all. */
enum class UtteranceEnded { Spoken, TooShort }

/**
 * Decides where one spoken utterance ends, from capture energy alone.
 *
 * Pure and clock-free: the caller supplies one frame at a time, so the silence rule is
 * unit-testable instead of being a hand-tuned constant buried inside a transport. The
 * caller owns the audio and the clock; this owns only the decision.
 *
 * @param silenceMs how long the level must stay under [speechFloor] to close an utterance
 * @param minSpeechMs speech shorter than this is noise (a cough, a door) and is discarded
 * @param frameMs how much wall time one [accept] call represents
 * @param speechFloor level at or above which a frame counts as speech
 */
class UtteranceAssembler(
    private val silenceMs: Int,
    private val minSpeechMs: Int,
    private val frameMs: Int,
    private val speechFloor: Float = 0.06f,
) {
    private var speechFrames = 0
    private var silentFrames = 0

    /** Latched outcome, cleared by [poll]. Held so the result survives until it is read. */
    private var pending: UtteranceEnded? = null

    /** Feed one frame's level. Speech after a pause resumes the same utterance. */
    fun accept(rms: Float) {
        if (pending != null) return
        if (rms >= speechFloor) {
            speechFrames++
            silentFrames = 0
            return
        }
        // Lead-in silence before any speech is not the end of anything.
        if (speechFrames == 0) return
        silentFrames++
        if (silentFrames * frameMs < silenceMs) return
        pending =
            if (speechFrames * frameMs >= minSpeechMs) {
                UtteranceEnded.Spoken
            } else {
                UtteranceEnded.TooShort
            }
    }

    /** The outcome once, then a reset ready for the next utterance. Null while still listening. */
    fun poll(): UtteranceEnded? {
        val ended = pending ?: return null
        pending = null
        speechFrames = 0
        silentFrames = 0
        return ended
    }
}
