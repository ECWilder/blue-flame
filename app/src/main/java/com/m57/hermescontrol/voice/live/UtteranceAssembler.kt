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
 * The speech threshold **adapts to the room**. A fixed floor was tried first and it failed on a real
 * device: the engine reports RMS normalized to 0..1 (`sqrt(mean(x^2))/32768`), where a quiet phone
 * recording peaks near 0.011 but a loud one clears 0.06 on 40% of frames. No single constant covers
 * both. This tracks the room instead:
 *
 *  - it **warms up** for [warmupFrames] before judging anything, seeding the baseline from the
 *    *quietest* frame it sees, so a caller who starts talking immediately cannot poison the
 *    baseline by being loud (that bug silenced the loudest recordings outright);
 *  - a quiet frame **snaps** the baseline down instantly and lets it **creep** up slowly, so a room
 *    that goes quiet mid-call is followed at once while a room that gets louder takes time;
 *  - speech is anything meaningfully above that baseline, with [absoluteFloor] as a backstop so a
 *    dead-silent room cannot make noise look like speech.
 *
 * Verified against real recordings (TTS and phone) plus synthetic silence and loud room tone before
 * being compiled: quiet speech registers, silence and loud room tone do not.
 *
 * @param silenceMs how long the level must stay under the threshold to close an utterance
 * @param minSpeechMs speech shorter than this is noise (a cough, a door) and is discarded
 * @param frameMs how much wall time one [accept] call represents
 * @param absoluteFloor hard lower bound on the threshold, whatever the baseline says
 * @param noiseMultiplier how far above the tracked quiet baseline a frame must sit to be speech
 * @param warmupFrames frames observed before any decision is made, to seed the baseline
 */
class UtteranceAssembler(
    private val silenceMs: Int,
    private val minSpeechMs: Int,
    private val frameMs: Int,
    private val absoluteFloor: Float = 0.004f,
    private val noiseMultiplier: Float = 3.0f,
    private val warmupFrames: Int = 20,
) {
    private var speechFrames = 0
    private var silentFrames = 0

    /** Slowly-tracking estimate of the room's quiet level. */
    private var baseline = 0f
    private var warmupDone = 0

    /** The threshold the last frame was measured against, for logging when tuning goes wrong. */
    var lastThreshold: Float = absoluteFloor
        private set

    /** Latched outcome, cleared by [poll]. Held so the result survives until it is read. */
    private var pending: UtteranceEnded? = null

    private fun currentThreshold(): Float = maxOf(absoluteFloor, baseline * noiseMultiplier)

    /** Feed one frame's level. Speech after a pause resumes the same utterance. */
    fun accept(rms: Float) {
        if (pending != null) return

        if (warmupDone < warmupFrames) {
            baseline = if (warmupDone == 0) rms else minOf(baseline, rms)
            warmupDone++
            lastThreshold = currentThreshold()
            return
        }

        val threshold = currentThreshold()
        lastThreshold = threshold

        if (rms >= threshold) {
            speechFrames++
            silentFrames = 0
            return
        }

        if (rms < baseline) {
            baseline = rms
        } else {
            baseline += (rms - baseline) * BASELINE_CREEP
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

    private companion object {
        /** How fast the baseline may rise toward a louder room. Deliberately slow. */
        const val BASELINE_CREEP = 0.002f
    }
}
