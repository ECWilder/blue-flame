package com.m57.hermescontrol.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log
import androidx.annotation.RequiresApi
import com.m57.hermescontrol.MainActivity
import com.m57.hermescontrol.share.IncomingShare
import com.m57.hermescontrol.share.ShareInbox

private const val TAG = "HermesAssistant"

/**
 * Handles a single assistant invocation.
 *
 * There is still no voice UI — every trigger (long-press power / corner swipe) opens the app in
 * the foreground, then closes the session. What is new is the screen: Android hands an assistant
 * the invoked-from view hierarchy as an [AssistStructure], and this app used to receive it and
 * drop it on the floor.
 *
 * [onShow] fires for every invocation but never carries the assist data; only the two
 * `onHandleAssist` overloads do. Both still route to the same guarded launch so the app opens
 * exactly once per session. The deprecated 3-arg callback is kept so the launch works on every
 * supported API level (the framework's [AssistState] default forwards to it below API 29) — and it
 * is the only one carrying the structure on those levels, so both overloads capture.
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
    private var launchHandled = false

    override fun onShow(
        args: Bundle?,
        showFlags: Int,
    ) {
        super.onShow(args, showFlags)
        // No structure on this callback by design; onHandleAssist carries it. Logged because if
        // that callback never arrives, this line is the only evidence that the session ran at all.
        Log.i(TAG, "assistant session shown")
        launchHermesAndFinish()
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
        captureScreen(state.assistStructure, "onHandleAssist(AssistState)")
        launchHermesAndFinish()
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
            if (text.isBlank()) return
            val block =
                AssistTextExtractor.asPromptBlock(
                    screenText = text,
                    sourcePackage = structure?.activityComponent?.packageName,
                )
            if (block.isBlank()) return
            ShareInbox.offer(IncomingShare(text = block))
            Log.i(TAG, "capture staged ${block.length} chars for the composer")
        } catch (t: Throwable) {
            // Never let a capture failure take the session down with it. Swallowed, but loudly:
            // this path's only previous failure mode was silence.
            Log.e(TAG, "capture failed via $source", t)
        }
    }

    private fun launchHermesAndFinish() {
        if (launchHandled) return
        launchHandled = true

        val intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        context.startActivity(intent)

        finish()
    }
}
