package com.m57.hermescontrol.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.util.Log
import androidx.annotation.RequiresApi
import com.m57.hermescontrol.MainActivity
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.notification.NotificationReplyReceiver
import com.m57.hermescontrol.notification.ReplyNotificationTracker
import com.m57.hermescontrol.notification.replyNotificationScopeId
import com.m57.hermescontrol.share.IncomingShare
import com.m57.hermescontrol.share.ShareInbox

private const val TAG = "HermesAssistant"

/**
 * `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT`, value 256.
 *
 * Added after this app's compile SDK, so it is a literal rather than a named constant. Recent Android
 * splits "start a session for the assist gesture" from "include what is on screen in the structure":
 * `SHOW_WITH_ASSIST` alone is accepted and delivers an EMPTY band, which is exactly what the device
 * log shows (`onHandleAssist: empty band, still waiting for the screen`). The documented requirement
 * is that this flag rides alongside `SHOW_WITH_ASSIST`.
 */
private const val SHOW_WITH_ASSIST_SCREEN_CONTENT = 256

/** How long to wait for the assist callback before finishing the session anyway. */
private const val NO_DATA_TIMEOUT_MS = 2_000L

/**
 * Handles a single assistant invocation.
 *
 * There is still no voice UI — every trigger (long-press power / corner swipe) opens the app in
 * the foreground, then closes the session. What is new is the screen: Android hands an assistant
 * the invoked-from view hierarchy as an [AssistStructure], and this app used to receive it and
 * drop it on the floor.
 *
 * Ordering matters here and is not obvious, and there are two separate traps:
 *
 * 1. The framework calls `show()` before it hands over assist data
 *    (`VoiceInteractionSessionConnection.showLocked` → `mSession.show(...)` →
 *    `processPendingAssistData()`, with later arrivals through `onAssistDataReceivedLocked`), and
 *    finishing inside [onShow] nulls the server-side session, after which every assist callback is
 *    dropped at `if (mSession == null) return;`. So the capture happens in the callbacks that
 *    actually carry the structure, and a short timeout covers the case where none ever arrives.
 *
 * 2. A gesture whose show request carried no `SHOW_WITH_ASSIST` makes the platform fire a *null*
 *    assist callback for that first show (`doHandleAssistWithoutData`). Asking for the data
 *    ourselves — `show(Bundle, SHOW_WITH_ASSIST)`, the documented purpose of that method — does not
 *    cancel that already-queued null; it arrives first, while the real structure is still one
 *    process round trip away. Treating it as a failure and finishing there wins the race and the
 *    real structure is dropped on a dead session. So a null band while we are the ones who asked
 *    means "keep waiting", and only the timeout ends an attempt nobody answers.
 *
 * The capture is parked in [ShareInbox] rather than sent, reusing the existing #1601 lane: the
 * text lands in the composer once the chat is connected, and nothing staged is ever auto-sent.
 * The question still goes where it always went, with the screen quoted above it, and the human is
 * the one who presses send.
 *
 * Every branch of the capture logs, on purpose. The first build shipped without a single log line,
 * so a silent failure was indistinguishable from an empty screen — "nothing appeared in the
 * composer" could not be read off the device. Now the log names the callback, whether a structure
 * arrived, how much text came out, and whether it was staged.
 */
class AssistantSession(
    context: Context,
) : VoiceInteractionSession(context) {
    private val main = Handler(Looper.getMainLooper())
    private var launched = false

    /** True once this attempt has asked the platform for the screen; drives the null-band rule. */
    private var requestedData = false

    companion object {
        /**
         * When the last self-request was made, process-wide.
         *
         * This must NOT be per-instance. The framework creates a NEW session for the `show()` issued
         * below, so an instance field resets on every lap and the request re-arms forever: one press
         * measured **865 sessions in a burst**, each firing every diagnostic channel at the owner.
         * A wall-clock debounce survives session recreation and a rapid double-trigger.
         */
        private var screenRequestedAtMs = 0L
        private const val SCREEN_REQUEST_DEBOUNCE_MS = 15_000L

        /**
         * The screen as it looked when the gesture arrived, read before this app can cover it.
         *
         * The launch is held until the assist data arrives, but the session our own `show()` creates
         * re-enters `onShow` with `flags=0`, and a read taken at the timeout then photographs Hermes'
         * own window instead of hers. Process-wide because that second session is a different
         * instance, and consumed once so a stale screen can never be reused.
         */
        @Volatile
        private var earlyScreenText: String? = null

        private fun canRequestScreen(): Boolean =
            System.currentTimeMillis() - screenRequestedAtMs > SCREEN_REQUEST_DEBOUNCE_MS

        private fun markScreenRequested() {
            screenRequestedAtMs = System.currentTimeMillis()
        }
    }

    /** Why the attempt has produced nothing so far; staged once if it ends that way. */
    private var waitingReason: String? = null

    /** A "nothing captured" note is parked in the composer at most once per invocation. */
    private var stagedDiagnostic = false

    private val finishWithoutData =
        Runnable {
            val reason = waitingReason ?: "no screen captured within ${NO_DATA_TIMEOUT_MS}ms"
            Log.i(TAG, "attempt ending without data: $reason")
            // Before declaring failure, try the other door: the assist API hands us nothing on this
            // device, so read the screen ourselves. Staging happens there when it succeeds.
            if (!captureFromScreenReader()) {
                stageDiagnosticOnce(reason)
            }
            // The app must still open when no screen data ever arrives, or the gesture would look
            // broken rather than capture-less.
            launchHermes()
            finish()
        }

    override fun onPrepareShow(
        args: Bundle?,
        showFlags: Int,
    ) {
        super.onPrepareShow(args, showFlags)
        // The pair here is (this session, the app activity it launches), so a session window would
        // only flash an empty focus-stealing layer over the app for the round trip. The documented
        // place for this is onPrepareShow; unlike hide() it does not cancel the assist request that
        // the capture is waiting on.
        setUiEnabled(false)
    }

    override fun onShow(
        args: Bundle?,
        showFlags: Int,
    ) {
        super.onShow(args, showFlags)
        Log.i(TAG, "assistant session shown flags=$showFlags")
        CaptureReporter.report(context, "session shown, flags=$showFlags")
        if (showFlags and VoiceInteractionSession.SHOW_WITH_ASSIST == 0 && canRequestScreen()) {
            // The gesture-started request asked for NO assist data, and the framework answers that
            // by handing the session deliberate nulls: showLocked computes
            // `assistDataRequestNeeded = fetchData || fetchScreenshot`, and when it is false it calls
            // doHandleAssistWithoutData, which invokes onHandleAssist(taskId, token, null, null, null).
            // So ask for the screen ourselves — the documented purpose of show(Bundle, int).
            //
            // Two details that matter:
            //  - posted, not called inline, because onShow is running INSIDE the server's show path
            //    and show() re-enters it;
            //  - the launch is held until the data arrives, so the structure is collected while HER
            //    screen is still the top activity rather than our own. The request is dispatched with
            //    `checkActivityIsTop` for the focused activity, so launching first would have it
            //    refused.
            // Read the screen NOW, while her app is still the foreground window. Everything below
            // races with our own launch, and this is the only moment that cannot lose that race.
            earlyScreenText = ScreenReaderService.snapshotOrNull()
            requestedData = true
            markScreenRequested()
            waitingReason = "asked for the screen, still waiting"
            CaptureReporter.report(context, "gesture requested no screen data; asking for it")
            main.post {
                show(
                    Bundle(),
                    VoiceInteractionSession.SHOW_WITH_ASSIST or SHOW_WITH_ASSIST_SCREEN_CONTENT,
                )
            }
            armTimeout()
            return
        }
        // A session created by our own show() re-enters here with flags=0. Launching now would cover
        // the screen before the request we are waiting on is even dispatched (it is checked against
        // the top activity), and the late read would then only see this app. So wait for the answer:
        // the timeout is what opens the app when nothing comes back.
        val weAskedForIt = requestedData || !canRequestScreen()
        if (weAskedForIt) {
            waitingReason = "waiting for the screen we asked for"
            CaptureReporter.report(context, "waiting for the screen we asked for")
            armTimeout()
            return
        }
        launchHermes()
        armTimeout()
    }

    private fun armTimeout() {
        main.removeCallbacks(finishWithoutData)
        main.postDelayed(finishWithoutData, NO_DATA_TIMEOUT_MS)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onHandleAssist(
        data: Bundle?,
        structure: AssistStructure?,
        content: AssistContent?,
    ) {
        handleAssist(structure, "onHandleAssist(3-arg)")
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onHandleAssist(state: AssistState) {
        // Delivered once per activity on Q+, focused one first; a secondary window is not the screen
        // the user was looking at. Logged because a silent skip here would look identical to a
        // capture that ran and found nothing.
        if (!state.isFocused) {
            waitingReason = "state not focused (index=${state.index} of ${state.count})"
            Log.i(TAG, waitingReason!!)
            CaptureReporter.report(context, waitingReason!!)
            return
        }
        handleAssist(state.assistStructure, "onHandleAssist(AssistState)")
    }

    /**
     * The one place a capture decision is made, for both callbacks.
     *
     * A structure-less callback is NOT automatically a failure — see trap 2 in the class comment.
     * While we are the ones who asked for the screen, an empty band means "keep waiting"; the
     * timeout is what ends an attempt that never gets answered.
     */
    private fun handleAssist(
        structure: AssistStructure?,
        source: String,
    ) {
        if (structure == null && requestedData) {
            waitingReason = "$source: empty band, still waiting for the screen"
            Log.i(TAG, waitingReason!!)
            CaptureReporter.report(context, waitingReason!!)
            return
        }
        captureScreen(structure, source)
        launchHermesAndFinish()
    }

    /**
     * Park whatever was on screen so the composer can offer it with the next question.
     *
     * A blank capture is deliberately not parked as content: on a home screen or a lock screen there
     * is nothing worth attaching, and an empty quoted block in the composer would be noise to delete
     * before typing. "Blank" here also covers "the structure never arrived", and the log line tells
     * those two apart instead of guessing.
     */
    private fun captureScreen(
        structure: AssistStructure?,
        source: String,
    ) {
        try {
            val windows = structure?.windowNodeCount ?: 0
            val text = AssistTextExtractor.extract(structure)
            Log.i(
                TAG,
                "capture via $source: gotStructure=${structure != null} windows=$windows chars=${text.length}",
            )
            if (text.isBlank()) {
                stageDiagnosticOnce("$source: got=${structure != null} windows=$windows, no text")
                return
            }
            val block =
                AssistTextExtractor.asPromptBlock(
                    screenText = text,
                    sourcePackage = structure?.activityComponent?.packageName,
                )
            waitingReason = null
            if (block.isBlank()) {
                stageDiagnosticOnce("$source: block came out blank ($windows windows)")
                return
            }
            ShareInbox.offer(IncomingShare(text = block))
            Log.i(TAG, "capture staged ${block.length} chars for the composer")
            // Deliberately counts only, never the text: a notification sits on the lock screen.
            CaptureReporter.report(
                context,
                "$source: staged ${block.length} chars from $windows windows",
            )
        } catch (t: Throwable) {
            // Never let a capture failure take the session down with it. Swallowed, but loudly:
            // this path's only previous failure mode was silence.
            Log.e(TAG, "capture failed via $source", t)
            stageDiagnosticOnce("$source: threw ${t::class.simpleName}")
        }
    }

    /**
     * Last resort: read the screen through the accessibility service.
     *
     * Returns true when text was staged, in which case the attempt is a success and nothing is
     * reported as a failure. Returns false — quietly, with a log line — when the service is not
     * enabled or the screen holds nothing readable.
     */
    private fun captureFromScreenReader(): Boolean {
        if (!ScreenReaderService.isEnabled()) {
            CaptureReporter.report(context, "screen reader not enabled; nothing to read")
            return false
        }
        // Prefer what was read at the gesture: by now this app may be the foreground window, and a
        // fresh read would return our own conversation rather than hers.
        val text = earlyScreenText ?: ScreenReaderService.snapshotOrNull() ?: return false
        earlyScreenText = null
        if (text.isBlank()) return false
        val block = AssistTextExtractor.asPromptBlock(screenText = text, sourcePackage = null)
        if (block.isBlank()) return false
        ShareInbox.offer(IncomingShare(text = block))
        Log.i(TAG, "screen reader staged ${block.length} chars for the composer")
        CaptureReporter.report(context, "screen reader staged ${block.length} chars")
        return true
    }

    override fun onAssistStructureFailure(failure: Throwable) {
        // One band lost, not necessarily the whole attempt: the timeout decides that, so this only
        // reports and records the reason instead of parking a line in the composer.
        waitingReason = "structure transfer failed: ${failure::class.simpleName}"
        Log.e(TAG, waitingReason!!, failure)
        CaptureReporter.report(context, waitingReason!!)
    }

    /**
     * Park a "nothing was captured" note in the composer, once.
     *
     * Every branch used to stage its own line, so one invocation could leave two or three of them and
     * someone testing repeatedly ended up with a page of diagnostics in place of her message. One
     * line per invocation still proves the staging lane works without becoming the message.
     */
    private fun stageDiagnosticOnce(message: String) {
        if (stagedDiagnostic) {
            CaptureReporter.report(context, message)
            return
        }
        stagedDiagnostic = true
        CaptureReporter.reportAndStage(context, message)
    }

    private fun launchHermes() {
        if (launched) return
        launched = true

        val intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        // Land in the conversation the person was last in rather than a fresh draft.
        //
        // "Restore Last Session" does not cover this launch: it applies to a cold start, and
        // FLAG_ACTIVITY_CLEAR_TOP re-enters the running app through onNewIntent instead. The app
        // already has the right path — the action a notification tap uses, which routes through
        // NavigationController.openChatSessionFromNotification on both onCreate and onNewIntent — so
        // we borrow it rather than inventing one. The unscoped variant needs only the session id.
        val sessionId = AuthManager.getLastOpenedSessionId()
        val scope = replyNotificationScopeId()
        if (sessionId.isNullOrBlank() || scope.isNullOrBlank()) {
            CaptureReporter.report(context, "no last session/scope recorded; opening a fresh chat")
        } else {
            // The SCOPED variant, not the plain one. Both end at
            // NavigationController.openChatSessionFromNotification, but only this one waits for
            // AuthManager to reach Ready before navigating — the plain one fires immediately and its
            // navigation is dropped while the app is still starting, which lands her on a fresh draft
            // even though the session id was correct.
            intent.action = MainActivity.ACTION_OPEN_SCOPED_CHAT_FROM_NOTIFICATION
            intent.putExtra(NotificationReplyReceiver.EXTRA_SESSION_ID, sessionId)
            intent.putExtra(ReplyNotificationTracker.EXTRA_SCOPE_ID, scope)
            CaptureReporter.report(context, "opening the last chat session, not a fresh draft")
        }
        context.startActivity(intent)
    }

    private fun launchHermesAndFinish() {
        main.removeCallbacks(finishWithoutData)
        launchHermes()
        finish()
    }
}
