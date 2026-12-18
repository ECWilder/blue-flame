package com.m57.hermescontrol.assistant

import kotlinx.serialization.Serializable

/**
 * What the system assistant gesture (long-press Home / corner swipe) does when it is invoked.
 *
 * One setting, several behaviours, chosen by the user rather than hardcoded. [RESUME_AND_CALL] is
 * the default because it is the one that turns the gesture into a way back into an ongoing
 * conversation rather than a fresh start every time.
 */
@Serializable
enum class AssistantGestureAction {
    /** Resume the most recently opened chat session and start a live voice call inside it. */
    RESUME_AND_CALL,

    /** Start a live voice call in a brand-new session, ignoring the last one. */
    NEW_CALL,

    /**
     * The pre-existing behaviour: open the voice panel, hear one question, speak one answer, and
     * hand the screen text to the session. No live call, nothing continuous.
     */
    ASK_PANEL,

    /** Just open the app on the last session. Touch no microphone at all. */
    OPEN_LAST_SESSION,
    ;

    /**
     * Whether this action needs the microphone. Used to decide whether the gesture may touch audio
     * before the user has actually seen anything.
     */
    val usesMicrophone: Boolean
        get() = this != OPEN_LAST_SESSION

    /** Whether this action opens the continuous live call rather than the one-shot panel. */
    val opensLiveCall: Boolean
        get() = this == RESUME_AND_CALL || this == NEW_CALL
}
