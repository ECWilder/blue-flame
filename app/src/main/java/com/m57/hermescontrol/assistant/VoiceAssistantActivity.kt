package com.m57.hermescontrol.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.local.DataScope
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.data.session.ActiveSessionHolder
import com.m57.hermescontrol.data.ws.ConnectionStatus
import com.m57.hermescontrol.data.ws.HermesWsClient
import com.m57.hermescontrol.data.ws.WsEvent
import com.m57.hermescontrol.data.ws.contract.DESKTOP_SESSION_SOURCE
import com.m57.hermescontrol.data.ws.contract.PromptSubmitParams
import com.m57.hermescontrol.data.ws.contract.RpcMethods
import com.m57.hermescontrol.data.ws.contract.SessionResumeParams
import com.m57.hermescontrol.notification.NotificationReplyReceiver
import com.m57.hermescontrol.theme.HermesControlTheme
import com.m57.hermescontrol.theme.ThemePreference
import com.m57.hermescontrol.ui.chat.components.AndroidPcmOutput
import com.m57.hermescontrol.ui.chat.components.AndroidSpeechPlayer
import com.m57.hermescontrol.ui.chat.components.AndroidSpeechSynthesizer
import com.m57.hermescontrol.ui.chat.components.GatewaySpeechConnection
import com.m57.hermescontrol.ui.chat.components.SpeechController
import com.m57.hermescontrol.ui.chat.components.SpeechPcmCache
import com.m57.hermescontrol.ui.chat.components.SpeechRequest
import com.m57.hermescontrol.ui.chat.components.StreamingSpeechPlayer
import com.m57.hermescontrol.ui.chat.components.openSpeechResource
import com.m57.hermescontrol.ui.chat.components.speechRequestTimeoutMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val TAG = "HermesAssistant"

/**
 * The assistant gesture's voice panel: hear a question, send it with the screen it was asked about,
 * speak the answer.
 *
 * Why a plain activity in our own app instead of `VoiceInteractionSession.startVoiceActivity`: that
 * is the official route, but ColorOS already interferes with assistant-owned UI on this device (see
 * the OEM notes), and a plain activity is the shape that demonstrably opens from the gesture.
 *
 * Four things in here are load-bearing and easy to get wrong later:
 *
 * 1. **The mic indicator is not decoration.** [VoicePanelState.live] is set true the moment
 *    `startListening` is called and false the moment the recognizer stops, errors, or the activity
 *    pauses. Nothing else writes it, so it cannot claim to be listening while it is not.
 * 2. **Listening is in-app and bounded.** `SpeechRecognizer` here, not the `RecognizerIntent`
 *    hand-off the composer mic uses — the hand-off leaves the app, which is wrong for a panel that
 *    has to show its own state. It only ever starts from `onResume` and stops in `onPause`.
 * 3. **Sending is on a beat, not a tap.** Adora's call: after the final transcript there is a
 *    visible ~1.2s pause with the screen block on screen, then the prompt goes unless Cancel was
 *    tapped. Hands-free is the point; a confirm tap would defeat it.
 * 4. **Speaking reuses the chat's gateway speech stack, never a named voice.** The controller is
 *    built here exactly as `rememberChatSpeech` builds one, so it speaks whatever the gateway is
 *    configured for.
 *
 * Every branch reports through [CaptureReporter], so the device log tells the story without adb
 * having to guess which step died.
 */
class VoiceAssistantActivity : ComponentActivity() {
    companion object {
        /** The quoted screen block, already in prompt shape (`AssistTextExtractor.asPromptBlock`). */
        const val EXTRA_SCREEN_BLOCK = "com.m57.hermescontrol.assistant.EXTRA_SCREEN_BLOCK"

        /** Visible pause between hearing the question and sending it. */
        private const val SEND_BEAT_MS = 1_200L

        /** Budget for reaching the gateway's websocket. */
        private const val CONNECT_TIMEOUT_MS = 15_000L

        /** Budget for one RPC round trip (`session.resume`, `prompt.submit`). */
        private const val RPC_TIMEOUT_MS = 20_000L

        /** How long the panel waits for the answer before saying it did not come. */
        private const val REPLY_TIMEOUT_MS = 120_000L

        /**
         * Silence restarts listening indefinitely rather than giving up, so there is no retry cap:
         * only a real engine error, Cancel, or leaving the panel ends an attempt.
         */
        private const val RETRY_DELAY_MS = 400L

        /** Longer pause between restarts once silence has repeated a few times. */
        private const val LONG_WAIT_MS = 1_500L

        /** One request object for every utterance, so a second answer replaces the first. */
        private const val SPEECH_REQUEST_ID = "assistant-voice"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = MutableStateFlow(VoicePanelState())

    private var recognizer: SpeechRecognizer? = null
    private var onDeviceRecognizer = false
    private var swappedRecognizer = false
    private var listenRetries = 0
    private var micLive = false
    private var permissionAsked = false

    private var stage = VoicePanelStage.LISTENING
    private var transcript = ""
    private var reply = ""
    private var errorMessage: String? = null

    private var screenBlock = ""
    private var sessionId: String? = null
    private var runtimeSessionId: String? = null
    private var sent = false
    private var leaseHeld = false

    private var beatJob: Job? = null
    private var sendJob: Job? = null
    private var pendingReply: CompletableDeferred<String>? = null
    private var speechController: SpeechController? = null

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startListening()
            } else {
                fail(getString(R.string.assistant_voice_permission))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        screenBlock = intent.getStringExtra(EXTRA_SCREEN_BLOCK).orEmpty()
        sessionId = assistantSessionId(intent)
        Log.i(TAG, "voice panel opened")

        setContent {
            HermesControlTheme(themePreference = ThemePreference.DARK) {
                val panelState by state.collectAsStateWithLifecycle()
                VoiceAssistantPanel(
                    state = panelState,
                    onCancel = ::cancel,
                    onStop = ::stopSpeaking,
                )
            }
        }
        CaptureReporter.report(
            this,
            "voice panel opened, screen block=${screenBlock.length} chars, session=${sessionId != null}",
        )
        watchForReply()
    }

    /**
     * The session this panel speaks into.
     *
     * The assistant session passes the same extras a notification reply carries, so the id is the
     * one the chat was last in; the fallback covers a launch with no extras at all.
     */
    private fun assistantSessionId(intent: Intent): String? =
        intent
            .getStringExtra(NotificationReplyReceiver.EXTRA_SESSION_ID)
            ?.takeIf { it.isNotBlank() }
            ?: AuthManager.getLastOpenedSessionId()

    override fun onResume() {
        super.onResume()
        if (sent || stage != VoicePanelStage.LISTENING || micLive) return
        if (hasMicPermission()) {
            startListening()
        } else if (!permissionAsked) {
            permissionAsked = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onPause() {
        super.onPause()
        // Mic discipline: the microphone exists for exactly as long as this panel is the one the
        // person is looking at.
        stopListening()
    }

    override fun onStop() {
        super.onStop()
        speechController?.stop()
    }

    override fun onDestroy() {
        stopListening()
        recognizer?.destroy()
        recognizer = null
        speechController?.reset()
        speechController = null
        if (leaseHeld) {
            HermesWsClient.releaseExternalActivityConnectionLease()
            leaseHeld = false
        }
        // Cancel the scope before touching the deferred: the waiter then ends as a normal
        // cancellation of its own job rather than an exception with nowhere to go.
        scope.cancel()
        pendingReply = null
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun setStage(next: VoicePanelStage) {
        stage = next
        publish()
    }

    private fun publish() {
        state.value =
            VoicePanelState(
                stage = stage,
                live = micLive,
                transcript = transcript,
                screenBlock = screenBlock,
                reply = reply,
                error = errorMessage,
            )
    }

    private fun fail(message: String) {
        errorMessage = message
        micLive = false
        stage = VoicePanelStage.ERROR
        publish()
        CaptureReporter.report(this, "voice panel error: $message")
    }

    // ── Listening ────────────────────────────────────────────────────────────────────────────────

    private fun startListening() {
        if (sent || stage == VoicePanelStage.ERROR) return
        // One recognizer, started once. A second start on a live engine comes back as
        // ERROR_RECOGNIZER_BUSY (8), which is exactly what a duplicated panel launch produced.
        if (micLive) stopListening()
        val active = recognizer ?: createRecognizer() ?: return
        transcript = ""
        errorMessage = null
        micLive = true
        stage = VoicePanelStage.LISTENING
        publish()
        val which = if (onDeviceRecognizer) "on-device" else "default"
        val retry = if (listenRetries > 0) ", retry $listenRetries" else ""
        CaptureReporter.report(this, "mic open ($which recognizer)$retry")
        try {
            active.startListening(recognitionIntent())
        } catch (t: Throwable) {
            micLive = false
            fail(getString(R.string.assistant_voice_listen_failed))
            Log.e(TAG, "startListening threw", t)
        }
    }

    /**
     * Prefer the on-device recognizer: nothing leaves the phone, and it answers faster than a
     * network round trip. Falls back to the device default (Google's, on her phone), which is what
     * the composer mic already hands off to.
     */
    private fun createRecognizer(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            fail(getString(R.string.assistant_voice_no_recognizer))
            return null
        }
        onDeviceRecognizer = !swappedRecognizer && onDeviceRecognizerAvailable()
        return try {
            val created =
                if (onDeviceRecognizer) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(this)
                }
            created.setRecognitionListener(recognitionListener)
            created
        } catch (t: Throwable) {
            CaptureReporter.report(this, "recognizer creation failed: ${t::class.simpleName}")
            null
        }
    }

    /**
     * `isOnDeviceRecognitionAvailable` landed in API 33 while `createOnDeviceSpeechRecognizer` landed
     * in 31, so the newer check is the one that keeps both honest on older devices.
     */
    private fun onDeviceRecognizerAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)

    private fun recognitionIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Patience. The engine's default end-of-speech silence is short enough that a person
            // pausing to think reads as finished, and she talks while thinking. These are hints, not
            // guarantees, which is exactly why silence also restarts listening below.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2_000L)
        }

    private fun stopListening() {
        micLive = false
        try {
            recognizer?.cancel()
        } catch (t: Throwable) {
            Log.w(TAG, "recognizer cancel failed", t)
        }
        if (stage == VoicePanelStage.LISTENING) publish()
    }

    private val recognitionListener =
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                micLive = true
                publish()
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                micLive = false
                publish()
            }

            override fun onError(error: Int) {
                micLive = false
                publish()
                // A cancel() from onPause, or a result we already acted on, arrives here as
                // ERROR_CLIENT. That is not a panel failure and must never replace the panel.
                if (sent || stage != VoicePanelStage.LISTENING) return
                handleRecognitionError(error)
            }

            override fun onResults(results: Bundle?) {
                micLive = false
                if (sent || stage != VoicePanelStage.LISTENING) return
                val heard = firstResult(results)
                if (heard.isEmpty()) {
                    handleRecognitionError(SpeechRecognizer.ERROR_NO_MATCH)
                    return
                }
                onHeard(heard)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sent || stage != VoicePanelStage.LISTENING) return
                val heard = firstResult(partialResults)
                if (heard.isEmpty() || heard == transcript) return
                transcript = heard
                publish()
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }

    private fun firstResult(bundle: Bundle?): String =
        bundle
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()

    /**
     * Silence is not a failure: a person who pauses is still asking a question. So the two "nothing
     * usable yet" errors restart the recognizer instead of ending the panel, up to [MAX_LISTEN_RETRIES].
     */
    private fun handleRecognitionError(error: Int) {
        val silent = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
            // Transient: the engine was still finishing the previous request. Wait and try again
            // rather than swapping engines or declaring failure. Seen on device when two launches
            // raced for the microphone.
            CaptureReporter.report(this, "recognizer busy, retrying")
            scope.launch {
                delay(RETRY_DELAY_MS * 2)
                startListening()
            }
            return
        }
        if (silent) {
            // Silence is not failure. She pauses mid-thought, and a person who pauses is still asking
            // a question, so the mic stays open and the attempt continues until she is done or she
            // cancels it.
            listenRetries += 1
            val wait = if (listenRetries <= 3) RETRY_DELAY_MS else LONG_WAIT_MS
            CaptureReporter.report(this, "nothing heard (error $error), listening again ($listenRetries)")
            scope.launch {
                delay(wait)
                startListening()
            }
            return
        }
        if (onDeviceRecognizer && !swappedRecognizer) {
            // The on-device engine is present but cannot serve this locale (or its model is
            // missing). One fallback to the device default is worth more than an error card.
            swappedRecognizer = true
            listenRetries = 0
            CaptureReporter.report(this, "on-device recognizer failed ($error), falling back to the default")
            recognizer?.destroy()
            recognizer = null
            startListening()
            return
        }
        fail(getString(R.string.assistant_voice_listen_failed) + " ($error)")
    }

    // ── Sending ─────────────────────────────────────────────────────────────────────────────────

    private fun onHeard(heard: String) {
        transcript = heard
        listenRetries = 0
        stopListening()
        setStage(VoicePanelStage.HEARD)
        CaptureReporter.report(this, "heard ${heard.length} chars; sending in ${SEND_BEAT_MS}ms unless cancelled")
        beatJob?.cancel()
        beatJob =
            scope.launch {
                delay(SEND_BEAT_MS)
                send()
            }
    }

    private fun send() {
        if (sent) return
        sent = true
        val question = transcript.trim()
        if (question.isEmpty()) {
            fail(getString(R.string.assistant_voice_listen_failed))
            return
        }
        setStage(VoicePanelStage.SENDING)
        val awaited = CompletableDeferred<String>()
        pendingReply = awaited
        sendJob = scope.launch {
            try {
                val owner = awaitConnection()
                val generation = HermesWsClient.connectionGeneration
                runtimeSessionId = submit(owner, generation, question)
                CaptureReporter.report(this@VoiceAssistantActivity, "prompt sent to the session")
                val answer = withTimeout(REPLY_TIMEOUT_MS) { awaited.await() }
                speakAnswer(answer)
            } catch (e: TimeoutCancellationException) {
                fail(getString(R.string.assistant_voice_no_reply))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "voice prompt failed", t)
                fail(getString(R.string.assistant_voice_send_failed) + ": " + (t.message ?: t::class.simpleName))
            }
        }
    }

    /** The block first, exactly as the typed path builds it, then her question underneath. */
    private fun promptText(question: String): String = if (screenBlock.isBlank()) question else screenBlock + question

    /**
     * Reach the gateway before spending the question on a dead socket.
     *
     * The lease is the app's own mechanism for an activity that is not `MainActivity`: without it
     * the transport is free to drop the socket the moment the app looks backgrounded.
     */
    private suspend fun awaitConnection(): DataScope {
        withTimeout(CONNECT_TIMEOUT_MS) {
            AuthManager.initializationState.first { it == AuthManager.InitializationState.Ready }
        }
        val owner = AuthManager.currentDataScope() ?: error("no account is signed in")
        if (AuthManager.getToken().isNullOrBlank() && !AuthManager.isGatedMode()) {
            error("this build has no gateway token")
        }
        if (!leaseHeld) {
            HermesWsClient.acquireExternalActivityConnectionLease()
            leaseHeld = true
        }
        HermesWsClient.connect()
        withTimeout(CONNECT_TIMEOUT_MS) {
            HermesWsClient.connectionStatus.first { it == ConnectionStatus.CONNECTED }
        }
        return owner
    }

    private suspend fun submit(
        owner: DataScope,
        generation: Int,
        question: String,
    ): String {
        val stored = sessionId ?: error("no session to send to")
        val runtime =
            ActiveSessionHolder.resolveRuntimeSessionId(stored)
                ?: resumeSession(stored, owner, generation)
        HermesWsClient.callOnSocket(
            method = RpcMethods.PROMPT_SUBMIT,
            params = PromptSubmitParams(sessionId = runtime, text = promptText(question)),
            expectedOwner = owner,
            expectedGeneration = generation,
            timeoutMs = RPC_TIMEOUT_MS,
        )
        return runtime
    }

    /**
     * Same resume the notification reply path uses: the stored id names a conversation, but
     * `prompt.submit` needs the runtime id the gateway hands back for this socket.
     */
    private suspend fun resumeSession(
        stored: String,
        owner: DataScope,
        generation: Int,
    ): String {
        val profile = owner.activeProfileId.takeUnless { it == AuthManager.DEFAULT_PROFILE_ID }
        val result =
            HermesWsClient.callOnSocket(
                method = RpcMethods.SESSION_RESUME,
                params =
                    SessionResumeParams(
                        sessionId = stored,
                        source = DESKTOP_SESSION_SOURCE,
                        omitMessages = true,
                        profile = profile,
                    ),
                expectedOwner = owner,
                expectedGeneration = generation,
                timeoutMs = RPC_TIMEOUT_MS,
            )
        val runtime = result.sessionId?.takeIf { it.isNotBlank() } ?: error("resume returned no session id")
        ActiveSessionHolder.set(runtime, stored)
        return runtime
    }

    /**
     * Arm the reply watcher before anything is sent.
     *
     * A fast answer can land inside the same socket batch as the submit, so subscribing after the
     * send would race a reply that had already arrived.
     */
    private fun watchForReply() {
        scope.launch {
            HermesWsClient.events.collect { event ->
                if (event !is WsEvent.MessageComplete) return@collect
                val awaiting = pendingReply
                if (awaiting == null || awaiting.isCompleted) return@collect
                if (!belongsToThisTurn(event)) return@collect
                if (event.text.isBlank()) return@collect
                awaiting.complete(event.text)
            }
        }
    }

    private fun belongsToThisTurn(event: WsEvent.MessageComplete): Boolean {
        val runtime = runtimeSessionId ?: return false
        return event.sessionId == runtime || event.storedSessionId == sessionId
    }

    // ── Speaking ────────────────────────────────────────────────────────────────────────────────

    private fun speakAnswer(answer: String) {
        reply = answer
        setStage(VoicePanelStage.SPEAKING)
        CaptureReporter.report(this, "reply ${answer.length} chars, speaking it")
        val controller = speechController ?: buildSpeechController().also { speechController = it }
        controller.toggle(
            SpeechRequest(
                scopeKey = speechScopeKey(),
                messageId = SPEECH_REQUEST_ID,
                text = answer,
            ),
        )
    }

    /**
     * The chat screen's controller, built here instead of remembered.
     *
     * Identical wiring to `rememberChatSpeech`: streaming PCM from the gateway's own voice, with the
     * REST synthesizer as the fallback. No voice is ever named, so swapping her voice is a gateway
     * setting and not an app change.
     */
    private fun buildSpeechController(): SpeechController {
        val appContext: Context = this
        val dataScope = AuthManager.currentDataScope()
        val synthesizer =
            AndroidSpeechSynthesizer(
                context = appContext,
                api = ApiClient.hermesApi,
                profile = dataScope?.activeProfileId,
                serviceProvider = { text ->
                    GatewaySpeechConnection.capture(checkNotNull(dataScope)).service(speechRequestTimeoutMs(text))
                },
            )
        val player = AndroidSpeechPlayer(appContext)
        val streaming =
            dataScope?.let { captured ->
                StreamingSpeechPlayer(
                    frames = { request -> GatewaySpeechConnection.frames(captured, request.text) },
                    cacheFactory = { rate -> openSpeechResource { SpeechPcmCache(appContext.cacheDir, rate) } },
                    outputFactory = { rate -> openSpeechResource { AndroidPcmOutput(appContext, rate) } },
                )
            }
        val controller =
            SpeechController(
                scope = scope,
                synthesizer = synthesizer,
                player = player,
                onError = {
                    // The reply stays on screen; the status line is what says the voice failed.
                    errorMessage = getString(R.string.tts_error_synthesis)
                    if (stage == VoicePanelStage.SPEAKING) setStage(VoicePanelStage.ERROR)
                },
                streamingPlayer = streaming,
            )
        // The controller has no "finished" callback; its two id flows are the honest signal, and
        // both clear when playback ends, fails, or is stopped.
        scope.launch {
            combine(controller.speakingId, controller.preparingId) { speaking, preparing ->
                speaking != null || preparing != null
            }.collect { active ->
                if (!active && stage == VoicePanelStage.SPEAKING) setStage(VoicePanelStage.ANSWER)
            }
        }
        return controller
    }

    private fun speechScopeKey(): String =
        AuthManager
            .currentDataScope()
            ?.inMemoryKey(localKey = sessionId ?: "assistant")
            .orEmpty()

    private fun stopSpeaking() {
        when (stage) {
            VoicePanelStage.SPEAKING -> {
                speechController?.stop()
                CaptureReporter.report(this, "speech stopped by tap")
                setStage(VoicePanelStage.ANSWER)
            }

            VoicePanelStage.SENDING -> {
                // Nothing is being spoken yet, but a send that has not answered should still be
                // abandonable — and it must be the send coroutine that dies, not just the beat.
                pendingReply = null
                sendJob?.cancel()
                fail(
                    getString(
                        if (sent) {
                            R.string.assistant_voice_stopped_after_send
                        } else {
                            R.string.assistant_voice_cancelled
                        },
                    ),
                )
            }

            else -> Unit
        }
    }

    private fun cancel() {
        CaptureReporter.report(this, "voice panel cancelled")
        beatJob?.cancel()
        sendJob?.cancel()
        // No deferred cancel here: finish() tears the scope down, which cancels the waiter the
        // normal way instead of raising a cancellation nothing is waiting to catch.
        speechController?.reset()
        stopListening()
        finish()
    }
}
