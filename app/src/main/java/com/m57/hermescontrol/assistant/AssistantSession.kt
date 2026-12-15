package com.m57.hermescontrol.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import androidx.annotation.RequiresApi
import com.m57.hermescontrol.MainActivity
import com.m57.hermescontrol.share.IncomingShare
import com.m57.hermescontrol.share.ShareInbox

/**
 * Handles a single assistant invocation.
 *
 * There is still no voice UI — every trigger (long-press Home / corner swipe) opens the app in
 * the foreground, then closes the session. What is new is the screen: Android hands an assistant
 * the invoked-from view hierarchy as an [AssistStructure], and this app used to receive it and
 * drop it on the floor.
 *
 * [onShow] fires for every invocation; [onHandleAssist] additionally receives the assist data.
 * Both still route to the same guarded launch so the app opens exactly once per session. The
 * deprecated 3-arg [onHandleAssist] is kept so the launch works on every supported API level
 * (the framework's [AssistState] default forwards to it below API 29) — and it is now also the
 * only callback that carries the structure on those levels, so both overloads capture.
 *
 * The capture is parked in [ShareInbox] rather than sent, reusing the existing #1601 lane: the
 * text lands in the composer once the chat is connected, and nothing staged is ever auto-sent.
 * Her question still goes where it always went, with the screen quoted above it, and she is the
 * one who presses send.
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
        launchHermesAndFinish()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onHandleAssist(
        data: Bundle?,
        structure: AssistStructure?,
        content: AssistContent?,
    ) {
        captureScreen(structure)
        launchHermesAndFinish()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onHandleAssist(state: AssistState) {
        captureScreen(state.assistStructure)
        launchHermesAndFinish()
    }

    /**
     * Park whatever was on screen so the composer can offer it with the next question.
     *
     * A blank capture is deliberately not parked. On a home screen or a lock screen there is
     * nothing worth attaching, and an empty quoted block in the composer would be noise she has
     * to delete before she can type.
     */
    private fun captureScreen(structure: AssistStructure?) {
        val text = AssistTextExtractor.extract(structure)
        if (text.isBlank()) return
        val block =
            AssistTextExtractor.asPromptBlock(
                screenText = text,
                sourcePackage = structure?.activityComponent?.packageName,
            )
        if (block.isBlank()) return
        ShareInbox.offer(IncomingShare(text = block))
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
