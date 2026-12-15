package com.m57.hermescontrol.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

private const val TAG = "HermesScreenReader"

/** Depth cap: real hierarchies are shallow, and a runaway tree must not hang a traversal. */
private const val MAX_DEPTH = 40

/**
 * Reads the screen through the accessibility API, for the case the assist API refuses.
 *
 * Why this exists: on this device the assist gesture never yields a view hierarchy. The platform
 * accepts the session's own `SHOW_WITH_ASSIST` request and answers with an empty band — no error, no
 * data — even with `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT` alongside it. Every documented lever
 * on that path is spent (see `BUGS.md`), so the reading happens here instead.
 *
 * Deliberately narrow, and worth knowing before enabling it:
 *
 * - **On demand only.** It subscribes to window-state events purely because the platform requires an
 *   event type, and [onAccessibilityEvent] does nothing with them. It never streams, never stores,
 *   and never reads on its own initiative: a snapshot happens exactly when the assistant session
 *   asks for one, once.
 * - **Nothing is written down.** The text goes straight into the composer lane, same as the assist
 *   path, and only when the user presses send does it leave the device.
 * - **Password fields are skipped with their subtrees**, matching [AssistTextExtractor], rather than
 *   trusting the platform to have redacted them.
 * - **It can be turned off at any time** in Settings → Accessibility, and the assistant falls back to
 *   reporting that nothing was captured.
 */
class ScreenReaderService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
        Log.i(TAG, "screen reader connected")
        CaptureReporter.report(applicationContext, "screen reader connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally empty. The service reads only when asked; events are the price of being
        // allowed to ask at all.
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (active === this) active = null
        Log.i(TAG, "screen reader disconnected")
        return super.onUnbind(intent)
    }

    /**
     * The foreground window's visible text.
     *
     * Main thread only: node traversal is thread-affine, and every caller here is a session callback
     * or a handler post, which are already on it.
     */
    fun snapshot(): String? {
        val root = rootInActiveWindow
        if (root == null) {
            CaptureReporter.report(this, "screen reader: no active window")
            return null
        }
        val lines = ArrayList<String>()
        collect(root, lines, 0)
        val text = AssistTextExtractor.joinLines(lines, AssistTextExtractor.MAX_CHARS)
        CaptureReporter.report(this, "screen reader: ${lines.size} lines -> ${text.length} chars")
        return text.takeIf { it.isNotBlank() }
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        depth: Int,
    ) {
        if (depth > MAX_DEPTH) return
        // Whole subtree, not just this node: a password field's container may carry the label.
        if (node.isPassword) return
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1)
        }
    }

    companion object {
        @Volatile
        private var active: ScreenReaderService? = null

        /** True once the user has enabled this service in Settings → Accessibility. */
        fun isEnabled(): Boolean = active != null

        /** One-shot read of the foreground window; null when the service is not enabled. */
        fun snapshotOrNull(): String? = active?.snapshot()
    }
}
