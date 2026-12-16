package com.m57.hermescontrol.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.R

/** Which step of the spoken exchange the panel is on. */
internal enum class VoicePanelStage {
    LISTENING,
    HEARD,
    SENDING,
    SPEAKING,
    ANSWER,
    ERROR,
}

/**
 * Everything the panel draws.
 *
 * [live] is deliberately separate from [stage]: it is true only while the microphone is actually
 * open, so the indicator can never claim to be listening when it is not.
 */
internal data class VoicePanelState(
    val stage: VoicePanelStage = VoicePanelStage.LISTENING,
    val live: Boolean = false,
    val transcript: String = "",
    val screenBlock: String = "",
    val reply: String = "",
    val error: String? = null,
)

/**
 * The assistant panel: no chat UI, five honest states, two buttons.
 *
 * Tap-anywhere is wired to [onStop] only while speaking, so a barge-in does not need to find the
 * button with her eyes. The screen block is shown, not hidden, for the whole beat between hearing
 * the question and sending it: nothing goes out that she could not have seen first.
 */
@Composable
internal fun VoiceAssistantPanel(
    state: VoicePanelState,
    onCancel: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val background = Color(0xFF0E0E12)
    val dim = Color(0xFF9A9AA5)
    val accent = Color(0xFF7BE0C0)
    val waiting = stringResource(R.string.assistant_voice_waiting)
    val speaking = state.stage == VoicePanelStage.SPEAKING
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(background)
                .clickable(enabled = speaking, onClick = onStop),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                StatusRow(state = state, accent = accent, dim = dim)
                Text(
                    text = state.transcript.ifBlank { waiting },
                    color = Color(0xFFF2F2F5),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(top = 18.dp),
                )
                if (state.screenBlock.isNotBlank() && state.stage != VoicePanelStage.ANSWER) {
                    Text(
                        text = stringResource(R.string.assistant_voice_screen_context),
                        color = dim,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 20.dp),
                    )
                    Text(
                        text = state.screenBlock,
                        color = dim,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .heightIn(max = 180.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF17171D))
                                .padding(10.dp)
                                .verticalScroll(rememberScrollState()),
                    )
                }
                if (state.reply.isNotBlank()) {
                    Text(
                        text = state.reply,
                        color = Color(0xFFE8E8EC),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 20.dp)
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(onClick = onCancel) {
                    Text(text = stringResource(R.string.assistant_voice_cancel), color = dim)
                }
                if (speaking || state.stage == VoicePanelStage.SENDING) {
                    TextButton(onClick = onStop) {
                        Text(text = stringResource(R.string.assistant_voice_stop), color = accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRow(
    state: VoicePanelState,
    accent: Color,
    dim: Color,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (state.live) {
            Box(
                modifier =
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accent),
            )
            Text(
                text = stringResource(R.string.assistant_voice_mic_live),
                color = accent,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 8.dp),
            )
        } else {
            Text(
                text = stageLabel(state),
                color = dim,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun stageLabel(state: VoicePanelState): String =
    when (state.stage) {
        VoicePanelStage.LISTENING -> stringResource(R.string.assistant_voice_listening)
        VoicePanelStage.HEARD -> stringResource(R.string.assistant_voice_heard)
        VoicePanelStage.SENDING -> stringResource(R.string.assistant_voice_sending)
        VoicePanelStage.SPEAKING -> stringResource(R.string.assistant_voice_speaking)
        VoicePanelStage.ANSWER -> stringResource(R.string.assistant_voice_answer)
        VoicePanelStage.ERROR -> state.error ?: stringResource(R.string.assistant_voice_error)
    }
