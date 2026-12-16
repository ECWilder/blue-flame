package com.m57.hermescontrol.assistant

import android.app.assist.AssistStructure
import android.view.View

/**
 * Turns the assist structure Android hands an assistant at invocation into the text that
 * was actually on screen.
 *
 * The point: hold power on something confusing, ask what it means, and the question carries
 * the screen with it. Android already delivers that screen as an [AssistStructure] — before
 * this file the app received it and dropped it, so the assistant slot opened a launcher and
 * nothing else.
 *
 * Privacy: any node declaring the password autofill hint is skipped entirely, subtree
 * included, rather than trusting the platform to have redacted it. Whatever survives is
 * capped by [MAX_CHARS] before it reaches a prompt.
 */
object AssistTextExtractor {
    /** Cap on extracted text. A dense page is thousands of characters; a prompt is not free. */
    const val MAX_CHARS = 4000

    /** Phrases that mark a line as being about a one-time code. */
    private val CODE_CONTEXT =
        Regex(
            "verification|one[- ]?time|\\botp\\b|passcode|security code|auth(?:entication)? code|code is",
            RegexOption.IGNORE_CASE,
        )

    /** A short run of digits: the code itself. */
    private val DIGIT_CODE = Regex("\\b\\d{4,8}\\b")

    fun extract(structure: AssistStructure?): String {
        if (structure == null) return ""
        val lines = ArrayList<String>()
        for (i in 0 until structure.windowNodeCount) {
            val root = structure.getWindowNodeAt(i).rootViewNode ?: continue
            collect(root, lines)
        }
        return joinLines(lines, MAX_CHARS)
    }

    private fun collect(
        node: AssistStructure.ViewNode,
        out: MutableList<String>,
    ) {
        // Drop the whole subtree, not just this node's text.
        if (isSensitive(node.autofillHints)) return

        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            out.add(text)
        } else {
            val description = node.contentDescription?.toString()?.trim()
            if (!description.isNullOrEmpty()) out.add(description)
        }

        for (i in 0 until node.childCount) {
            collect(node.getChildAt(i), out)
        }
    }

    /**
     * True when a node carries the password autofill hint.
     *
     * [View.AUTOFILL_HINT_PASSWORD] is a compile-time String constant, so this stays
     * callable from a plain JVM unit test with no Android framework on the classpath.
     */
    fun isSensitive(hints: Array<String>?): Boolean = hints?.any { it == View.AUTOFILL_HINT_PASSWORD } == true

    /** Join lines, dropping blanks and consecutive duplicates, then cap at [maxChars]. */
    fun joinLines(
        lines: List<String>,
        maxChars: Int = MAX_CHARS,
    ): String {
        val out = StringBuilder()
        var previous: String? = null
        for (raw in lines) {
            val line = redactCodes(raw.trim(), previous)
            if (line.isEmpty() || line == previous) continue
            val added = line.length + if (out.isEmpty()) 0 else 1
            if (out.length + added > maxChars) break
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
            previous = line
        }
        return out.toString()
    }

    /**
     * Hide one-time codes.
     *
     * A screen read takes the whole screen, and the whole screen can hold a portal code, a bank code,
     * or a two-factor code — none of which should end up quoted into a message. Redaction is
     * deliberately narrow: a bare short number is only touched when this line or the line above it
     * talks about a code, so counts and times are never mangled. The code itself usually sits on its
     * own line, which is why the previous line counts as context.
     */
    private fun redactCodes(
        line: String,
        previous: String?,
    ): String {
        if (line.isEmpty()) return line
        val hasContext = CODE_CONTEXT.containsMatchIn(line) || CODE_CONTEXT.containsMatchIn(previous.orEmpty())
        if (!hasContext) return line
        return DIGIT_CODE.replace(line) { match -> "•".repeat(match.value.length) }
    }

    /**
     * Wrap extracted screen text as a quoted block to sit at the top of the user's message.
     *
     * `prompt.submit` carries no context field (verified 2026-12-15), so the screen has to
     * travel inside the message itself. Quoting it keeps it visibly separate from the
     * question, which is the honest version: what was on screen is readable to the human who
     * is about to press send, not smuggled in behind her.
     */
    fun asPromptBlock(
        screenText: String,
        sourcePackage: String? = null,
    ): String {
        val body = screenText.trim()
        if (body.isEmpty()) return ""
        val header =
            sourcePackage
                ?.takeIf { it.isNotBlank() }
                ?.let { "> Screen context ($it), captured when I was invoked:" }
                ?: "> Screen context, captured when I was invoked:"
        val quoted = body.lineSequence().joinToString("\n") { "> $it" }
        return "$header\n$quoted\n\n"
    }
}
