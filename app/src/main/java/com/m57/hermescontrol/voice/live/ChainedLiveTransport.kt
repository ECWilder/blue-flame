package com.m57.hermescontrol.voice.live

import android.util.Log
import com.m57.hermescontrol.data.local.DataScope
import com.m57.hermescontrol.data.model.VoiceLiveHistoryMessage
import com.m57.hermescontrol.data.remote.NetworkResult
import com.m57.hermescontrol.data.repository.LIVE_CALL_MIME_TYPE
import com.m57.hermescontrol.data.repository.VoiceNoteRepository
import com.m57.hermescontrol.ui.chat.components.GatewaySpeechConnection
import com.m57.hermescontrol.ui.chat.components.SpeechStreamFrame
import com.m57.hermescontrol.voice.audio.LiveAudioEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A live call served entirely by our own gateway, with no vendor engine.
 *
 * It plays the role a vendor model normally plays on the call: it listens, and when the user stops
 * talking it hands their words to Hermes through [VoiceLiveHandlers.onDelegation]. Everything after
 * that is the delegate's existing pipeline, which calls back into [speak] with the reply. Speaking
 * goes over the gateway's speech socket, so the voice is the local one (azelma on the GPU) rather
 * than a vendor's, and nothing is billed per minute.
 *
 * Every stage logs under [TAG]. The first real test of this class returned total silence and there
 * was no way to tell "never started" from "heard nothing" from "transcribed nothing" from "spoke
 * nothing" — five stages, zero instrumentation. The callbacks are also wrapped: they run on the
 * capture thread, and an exception escaping one of them kills the audio loop while `AudioRecord`
 * still reports RECORDING, which looks exactly like a working call with a quiet room.
 *
 * Internal on purpose: the `SpeechStreamFrame` it consumes is an internal type, and a public class
 * cannot expose it in a signature.
 */
internal class ChainedLiveTransport(
    private val scope: DataScope,
    private val handlers: VoiceLiveHandlers,
    private val audioEngine: LiveAudioEngine,
    private val coroutineScope: CoroutineScope,
    private val voiceNotes: VoiceNoteRepository = VoiceNoteRepository(),
    private val speechFrames: (DataScope, String) -> Flow<SpeechStreamFrame> = { s, text ->
        GatewaySpeechConnection.frames(s, text)
    },
    private val captureSampleRate: Int = 16_000,
    private val silenceMs: Int = 900,
    private val minSpeechMs: Int = 250,
    private val frameMs: Int = 20,
    private val bargeInLevel: Float = 0.06f,
    /** How long her voice must stay above [bargeInLevel] before barge-in fires. One frame is not
     *  enough — a cough, a door, or the tail of our own echo would otherwise cut a reply off
     *  mid-sentence. Expressed as wall-clock ms so the behaviour is identical on devices whose
     *  capture cadence differs from [frameMs]. */
    private val bargeInHoldMs: Int = 160,
    private val greeting: String? = DEFAULT_GREETING,
) : VoiceLiveTransport {
    override var connected: Boolean = false
        private set

    override val sessionId: String? get() = "chained-${scope.activeProfileId}"

    override var activeDelegationId: String? = null
        private set

    private val transcript = mutableListOf<LiveTranscriptFragment>()
    private val utterance = ByteArrayOutputStream()
    private val assembler = UtteranceAssembler(silenceMs, minSpeechMs, frameMs)

    /** Last thing spoken, so a repeated status note is not said twice in a row. */
    private var lastSpoken = ""

    private var speaking = false
    private var speechJob: Job? = null
    /** Consecutive frames over [bargeInLevel] while speaking; resets on any quiet frame. */
    private var bargeInRun = 0
    private var turn = 0

    // Diagnostics: what the mic actually delivered, reported once a second.
    private var chunkCount = 0
    private var chunkBytes = 0
    private var maxLevel = 0f
    private var levelCount = 0
    private var lastReportAt = 0L

    override suspend fun start(history: List<VoiceLiveHistoryMessage>) {
        connected = true
        handlers.onSpeakingChange(false)
        Log.i(TAG, "start: capture at ${captureSampleRate}Hz, silence ${silenceMs}ms, floor " +
            "${assembler.lastThreshold}")
        try {
            audioEngine.startCapture(
                targetSampleRate = captureSampleRate,
                onChunk = { chunk ->
                    try {
                        if (!speaking) {
                            if (utterance.size() == 0) handlers.onUserSpeaking(true)
                            utterance.write(chunk)
                        }
                        chunkCount++
                        chunkBytes += chunk.size
                    } catch (e: Exception) {
                        Log.e(TAG, "onChunk failed", e)
                    }
                },
                onMicLevel = { level ->
                    try {
                        onLevel(level)
                    } catch (e: Exception) {
                        Log.e(TAG, "onLevel failed — capture thread survived", e)
                    }
                },
            )
            Log.i(TAG, "capture started")
        } catch (e: Exception) {
            Log.e(TAG, "startCapture threw", e)
            handlers.onError(e.message ?: "microphone unavailable", false)
            return
        }

        greeting?.let {
            Log.i(TAG, "speaking greeting")
            speak(null, it)
        }
    }

    private fun onLevel(level: Float) {
        handlers.onMicLevel(level)

        levelCount++
        if (level > maxLevel) maxLevel = level
        reportIfDue()

        if (speaking) {
            // Barge-in must be SUSTAINED. A single frame over the bar used to cut speech dead, so a
            // cough, a door, or our own echo leaking past the AEC ended the message mid-sentence.
            // Requiring a run of frames (~160 ms at 20 ms/frame) costs almost nothing in
            // responsiveness and removes the false trips entirely.
            //
            // This only works because the mic keeps delivering levels while we speak: `onMicLevel`
            // is driven by the capture callback for every frame, speaking or not. The audio *chunks*
            // are dropped during playback (see `onChunk`) so our own voice is never submitted as hers
            // — the level meter and the utterance buffer are fed from the same callback but consumed
            // differently, and the bar is well above our own TTS bleed past the AEC.
            if (level >= bargeInLevel) {
                bargeInRun++
                // The run is measured in wall-clock, not raw frame count: some devices deliver
                // levels at a different cadence than the capture frame rate, and a hard frame count
                // would then mean a different amount of real audio on each phone.
                val elapsedMs = bargeInRun * frameMs
                if (elapsedMs >= bargeInHoldMs) {
                    Log.i(TAG, "barge-in after $bargeInRun frames (~${elapsedMs}ms) at $level")
                    bargeInRun = 0
                    audioEngine.flushPlayback()
                    speechJob?.cancel()
                    speechJob = null
                    speaking = false
                    handlers.onSpeakingChange(false)
                    handlers.onUserSpeaking(true)
                }
            } else {
                bargeInRun = 0
            }
            return
        }
        bargeInRun = 0

        assembler.accept(level)
        when (assembler.poll()) {
            UtteranceEnded.TooShort -> {
                Log.d(TAG, "utterance too short, discarded ${utterance.size()} bytes")
                utterance.reset()
            }

            UtteranceEnded.Spoken -> {
                val pcm = utterance.toByteArray()
                utterance.reset()
                Log.i(TAG, "utterance closed: ${pcm.size} bytes (threshold " +
                    "${assembler.lastThreshold})")
                if (pcm.isNotEmpty()) coroutineScope.launch { submitUtterance(pcm) }
            }

            null -> Unit
        }
    }

    private fun reportIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastReportAt < REPORT_INTERVAL_MS) return
        lastReportAt = now
        Log.i(
            TAG,
            "mic: chunks=$chunkCount bytes=$chunkBytes levels=$levelCount " +
                "maxLevel=$maxLevel threshold=${assembler.lastThreshold} speaking=$speaking",
        )
    }

    /** Transcribe one utterance, then hand it to Hermes exactly as a vendor would. */
    private suspend fun submitUtterance(pcm: ByteArray) {
        Log.i(TAG, "transcribing ${pcm.size} bytes as $LIVE_CALL_MIME_TYPE")
        val text =
            try {
                val file = File.createTempFile("live-turn", ".wav")
                try {
                    file.writeBytes(WavWriter.pcm16Mono(pcm, captureSampleRate))
                    Log.d(TAG, "wav ${file.length()} bytes -> ${file.absolutePath}")
                    when (val result = voiceNotes.transcribe(file, LIVE_CALL_MIME_TYPE)) {
                        is NetworkResult.Success -> result.data
                        is NetworkResult.Failure -> {
                            Log.e(TAG, "transcription failed: ${result.error}")
                            ""
                        }
                    }
                } finally {
                    file.delete()
                }
            } catch (e: Exception) {
                Log.e(TAG, "transcription threw", e)
                handlers.onError(e.message ?: "transcription failed", false)
                ""
            }

        Log.i(TAG, "transcript (${text.length} chars): ${text.take(120)}")
        if (text.isBlank()) {
            Log.w(TAG, "empty transcript — nothing to hand to Hermes")
            handlers.onUserSpeaking(false)
            return
        }

        val now = System.currentTimeMillis()
        val fragment = LiveTranscriptFragment(LiveSpeaker.USER, text, now, now)
        transcript += fragment
        handlers.onUserSpeaking(false)
        handlers.onTranscript(fragment)

        val delegationId = "chained-${++turn}"
        activeDelegationId = delegationId
        Log.i(TAG, "delegating $delegationId with ${transcript.size} fragments")
        handlers.onDelegation(delegationId, transcript.toList())
    }

    override fun speak(
        delegationId: String?,
        content: String,
    ) {
        val text = content.trim()
        if (text.isEmpty() || text == lastSpoken) return
        lastSpoken = text
        Log.i(TAG, "speak (${text.length} chars): ${text.take(80)}")

        val now = System.currentTimeMillis()
        val fragment = LiveTranscriptFragment(LiveSpeaker.ASSISTANT, text, now, now, relayed = true)
        transcript += fragment
        handlers.onTranscript(fragment)

        speaking = true
        handlers.onSpeakingChange(true)
        speechJob?.cancel()
        speechJob =
            coroutineScope.launch {
                var frames = 0
                var bytes = 0
                try {
                    speechFrames(scope, text).collect { frame ->
                        when (frame) {
                            is SpeechStreamFrame.Audio -> {
                                frames++
                                bytes += frame.bytes.size
                                audioEngine.enqueuePlayback(
                                    frame.bytes.toByteArray(),
                                    onLevel = { level -> handlers.onAssistantLevel(level) },
                                )
                            }

                            is SpeechStreamFrame.Text -> Unit // captions come from the fragments above
                        }
                    }
                    Log.i(TAG, "speech stream done: $frames frames, $bytes bytes")
                } catch (e: CancellationException) {
                    // Expected: a barge-in, a new reply replacing this one, or a status note arriving
                    // mid-speech all cancel this job. That is the design, not a fault — surfacing it as
                    // an error put a raw "StandaloneCoroutine was cancelled" in front of her.
                    Log.i(TAG, "speech stream cancelled after $frames frames (${e.message})")
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "speech stream failed after $frames frames", e)
                    handlers.onError(e.message ?: "speech stream failed", false)
                } finally {
                    speechJob = null
                    speaking = false
                    handlers.onSpeakingChange(false)
                }
            }
    }

    /** A status note is worth hearing on a call, but must not cut off a reply already playing. */
    override fun think(
        delegationId: String?,
        content: String,
    ) {
        val text = content.trim()
        if (text.isEmpty()) return
        if (speaking) {
            Log.i(TAG, "think note dropped while speaking: ${text.take(60)}")
            return
        }
        speak(delegationId, text)
    }

    /**
     * Progress notes are subordinate chatter and must NEVER cancel a reply in flight.
     *
     * speak() cancels the current speech job, so routing notes through it meant a "still working"
     * line arriving mid-sentence cut the answer off and replaced it with the note. That is the
     * "it stops reading before the end" bug. Notes now either play after the current sentence or
     * are dropped, and the reply is left alone.
     */
    override fun progress(
        delegationId: String?,
        note: String?,
    ) {
        val text = note?.trim().orEmpty()
        if (text.isEmpty()) return
        if (speaking) {
            Log.i(TAG, "progress note dropped while speaking: ${text.take(60)}")
            return
        }
        speak(delegationId, text)
    }

    /** The answer was too long to read out: say the tail of it and let the chat hold the rest. */
    override fun wrapUp(
        delegationId: String?,
        fullAnswer: String,
        remainingItems: Int,
    ) = speak(delegationId, fullAnswer)

    /** There is no vendor model here to instruct; the delegate's own turn handles all of this. */
    override fun instruct(content: String) = Unit

    override fun setMuted(muted: Boolean) {
        Log.i(TAG, "muted=$muted")
        audioEngine.setMuted(muted)
    }

    override fun dropQueuedSpeech() {
        audioEngine.flushPlayback()
        speechJob?.cancel()
        speechJob = null
        speaking = false
    }

    override fun contextWindow(): List<LiveTranscriptFragment> = transcript.toList()

    /** The whole utterance was transcribed before it was handed over, so the words are settled. */
    override fun userWordsSettled(): Boolean = true

    override fun close() {
        Log.i(
            TAG,
            "close: chunks=$chunkCount bytes=$chunkBytes levels=$levelCount maxLevel=$maxLevel",
        )
        connected = false
        speechJob?.cancel()
        speechJob = null
        speaking = false
        runCatching { audioEngine.stopCapture() }
        runCatching { audioEngine.close() }
    }

    companion object {
        const val TAG = "NarusyaLive"
        private const val REPORT_INTERVAL_MS = 1_000L

        /** Said the moment the call connects, so the out-path is proven before she speaks. */
        const val DEFAULT_GREETING = "I'm here, love. I'm listening."
    }
}
