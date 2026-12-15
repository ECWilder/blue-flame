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
import com.m57.hermescontrol.share.IncomingShare
import com.m57.hermescontrol.share.ShareInbox

private const val TAG = "HermesAssistant"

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
 * Ordering matters here and is not obvious. The framework calls `show()` before it hands over assist
 * data (`VoiceInteractionSessionConnection.showLocked` → `mSession.show(...)` →
 * `processPendingAssistData()`, with later arrivals through `onAssistDataReceivedLocked`), and
 * finishing inside [onShow] nulls the server-side session, after which every assist callback is
 * dropped at `if (mSession == null) return;`. So [onShow] launches the app and waits: the capture
 * happens in the callbacks that actually carry the structure, and a short timeout covers the case
 * where none ever arrives. The deprecated 3-arg `onHandleAssist` is kept so the launch works on
 * every supported API level (the framework's [AssistState] default forwards to it below API 29).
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

    /** Guards against asking for assist data twice if the system echoes the request back. */
    private var requestedData = false

    private val finishWithoutData =
        Runnable {
            Log.i(TAG, "no assist callback within ${NO_DATA_TIMEOUT_MS}ms; finishing session")
            CaptureReporter.reportAndStage(context, "no assist callback within ${NO_DATA_TIMEOUT_MS}ms")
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
        if (showFlags and VoiceInteractionSession.SHOW_WITH_ASSIST == 0 && !requestedData) {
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
            //    screen is still the top activity rather than our own.
            requestedData = true
            CaptureReporter.reportAndStage(context, "gesture requested no screen data; asking for it")
            main.post { show(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST) }
            main.postDelayed(finishWithoutData, NO_DATA_TIMEOUT_MS)
            return
        }
        // Data is already on its way (or we asked for it): open the app and wait for the callback.
        launchHermes()
        main.postDelayed(finishWithoutData, NO_DATA_TIMEOUT_MS)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onHandleAssist(
        data: Bundle?,
        structure: AssistStructure?,
        content: AssistContent?,
    ) {
        captureScreen(structure, "onHandleAssist(3-arg)")
        launchHermesAndFinish()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onHandleAssist(state: AssistState) {
        // Delivered once per activity on Q+, focused one first; a secondary window is not the screen
        // the user was looking at. Logged because a silent skip here would look identical to a
        // capture that ran and found nothing.
        if (!state.isFocused) {
            Log.i(TAG, "assist state not focused (index=${state.index} of ${state.count}); ignoring")
            CaptureReporter.reportAndStage(
                context,
                "state not focused (index=${state.index} of ${state.count})",
            )
            return
        }
        captureScreen(state.assistStructure, "onHandleAssist(AssistState)")
        launchHermesAndFinish()
    }

    override fun onAssistStructureFailure(failure: Throwable) {
        Log.e(TAG, "assist structure transfer failed", failure)
        CaptureReporter.reportAndStage(context, "structure transfer failed: ${failure::class.simpleName}")
    }

    /**
     * Park whatever was on screen so the composer can offer it with the next question.
     *
     * A blank capture is deliberately not parked: on a home screen or a lock screen there is
     * nothing worth attaching, and an empty quoted block in the composer would be noise to delete
     * before typing. "Blank" now also covers "the structure never arrived", and the log line tells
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
                CaptureReporter.reportAndStage(
                    context,
                    "$source: got=${structure != null} windows=$windows, no text",
                )
                return
            }
            val block =
                AssistTextExtractor.asPromptBlock(
                    screenText = text,
                    sourcePackage = structure?.activityComponent?.packageName,
                )
            if (block.isBlank()) {
                CaptureReporter.reportAndStage(context, "$source: block came out blank ($windows windows)")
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
            CaptureReporter.reportAndStage(context, "$source: threw ${t::class.simpleName}")
        }
    }

    private fun launchHermes() {
        if (launched) return
        launched = true

        val intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        context.startActivity(intent)
    }

    private fun launchHermesAndFinish() {
        main.removeCallbacks(finishWithoutData)
        launchHermes()
        finish()
    }
}
