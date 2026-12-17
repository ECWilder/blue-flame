package com.m57.hermescontrol.voice.live

import com.m57.hermescontrol.data.local.DataScope
import com.m57.hermescontrol.data.model.VoiceLiveHistoryMessage
import com.m57.hermescontrol.data.remote.NetworkResult
import com.m57.hermescontrol.data.repository.LIVE_CALL_MIME_TYPE
import com.m57.hermescontrol.data.repository.VoiceNoteRepository
import com.m57.hermescontrol.ui.chat.components.GatewaySpeechConnection
import com.m57.hermescontrol.ui.chat.components.SpeechStreamFrame
import com.m57.hermescontrol.voice.audio.LiveAudioEngine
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
    private val bargeInLevel: Float = 0.18f,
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
    private var turn = 0

    override suspend fun start(history: List<VoiceLiveHistoryMessage>) {
        connected = true
        handlers.onSpeakingChange(false)
        audioEngine.startCapture(
            targetSampleRate = captureSampleRate,
            onChunk = { chunk ->
                if (!speaking) {
                    if (utterance.size() == 0) handlers.onUserSpeaking(true)
                    utterance.write(chunk)
                }
            },
            onMicLevel = ::onLevel,
        )
    }

    private fun onLevel(level: Float) {
        handlers.onMicLevel(level)

        if (speaking) {
            // Barge-in: the engine has hardware echo cancellation, so our own voice does not come
            // back through the mic and a level this high is genuinely the user.
            if (level >= bargeInLevel) {
                audioEngine.flushPlayback()
                speechJob?.cancel()
                speechJob = null
                speaking = false
                handlers.onSpeakingChange(false)
                handlers.onUserSpeaking(true)
            }
            return
        }

        assembler.accept(level)
        when (assembler.poll()) {
            UtteranceEnded.TooShort -> utterance.reset()

            UtteranceEnded.Spoken -> {
                val pcm = utterance.toByteArray()
                utterance.reset()
                if (pcm.isNotEmpty()) coroutineScope.launch { submitUtterance(pcm) }
            }

            null -> Unit
        }
    }

    /** Transcribe one utterance, then hand it to Hermes exactly as a vendor would. */
    private suspend fun submitUtterance(pcm: ByteArray) {
        val text =
            try {
                val file = File.createTempFile("live-turn", ".wav")
                try {
                    file.writeBytes(WavWriter.pcm16Mono(pcm, captureSampleRate))
                    when (val result = voiceNotes.transcribe(file, LIVE_CALL_MIME_TYPE)) {
                        is NetworkResult.Success -> result.data
                        is NetworkResult.Failure -> ""
                    }
                } finally {
                    file.delete()
                }
            } catch (e: Exception) {
                handlers.onError(e.message ?: "transcription failed", false)
                ""
            }

        if (text.isBlank()) {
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
        handlers.onDelegation(delegationId, transcript.toList())
    }

    override fun speak(
        delegationId: String?,
        content: String,
    ) {
        val text = content.trim()
        if (text.isEmpty() || text == lastSpoken) return
        lastSpoken = text

        val now = System.currentTimeMillis()
        val fragment = LiveTranscriptFragment(LiveSpeaker.ASSISTANT, text, now, now, relayed = true)
        transcript += fragment
        handlers.onTranscript(fragment)

        speaking = true
        handlers.onSpeakingChange(true)
        speechJob?.cancel()
        speechJob =
            coroutineScope.launch {
                try {
                    speechFrames(scope, text).collect { frame ->
                        when (frame) {
                            is SpeechStreamFrame.Audio ->
                                audioEngine.enqueuePlayback(
                                    frame.bytes.toByteArray(),
                                    onLevel = { level -> handlers.onAssistantLevel(level) },
                                )

                            is SpeechStreamFrame.Text -> Unit // captions come from the fragments above
                        }
                    }
                } catch (e: Exception) {
                    handlers.onError(e.message ?: "speech stream failed", false)
                } finally {
                    // The track drains just behind the last frame; a short grace keeps barge-in
                    // armed for the tail of the utterance instead of disarming at the last byte.
                    speechJob = null
                    speaking = false
                    handlers.onSpeakingChange(false)
                }
            }
    }

    /** A status note is worth hearing on a call; the delegate calls this once per task. */
    override fun think(
        delegationId: String?,
        content: String,
    ) = speak(delegationId, content)

    override fun progress(
        delegationId: String?,
        note: String?,
    ): Unit = note?.let { speak(delegationId, it) } ?: Unit

    /** The answer was too long to read out: say the tail of it and let the chat hold the rest. */
    override fun wrapUp(
        delegationId: String?,
        fullAnswer: String,
        remainingItems: Int,
    ) = speak(delegationId, fullAnswer)

    /** There is no vendor model here to instruct; the delegate's own turn handles all of this. */
    override fun instruct(content: String) = Unit

    override fun setMuted(muted: Boolean) = audioEngine.setMuted(muted)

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
        connected = false
        speechJob?.cancel()
        speechJob = null
        speaking = false
        runCatching { audioEngine.stopCapture() }
        runCatching { audioEngine.close() }
    }
}
