package com.m57.hermescontrol.ui.settings.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.R
import com.m57.hermescontrol.assistant.AssistantGestureAction
import com.m57.hermescontrol.ui.common.ExpressiveOutlinedButton as OutlinedButton
import com.m57.hermescontrol.ui.settings.SectionCard

/**
 * The assistant-gesture behaviour picker.
 *
 * One row showing the current choice, opening a radio list of every [AssistantGestureAction]. Kept
 * as a single settings row rather than four switches because the options are mutually exclusive —
 * two of them (a live call and a one-shot question) cannot both be what the gesture does.
 */
@Composable
internal fun AssistantGestureSection(
    action: AssistantGestureAction,
    onActionChange: (AssistantGestureAction) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    val options = remember {
        listOf(
            AssistantGestureAction.RESUME_AND_CALL to
                (R.string.settings_assistant_action_resume_call_title to
                    R.string.settings_assistant_action_resume_call_desc),
            AssistantGestureAction.NEW_CALL to
                (R.string.settings_assistant_action_new_call_title to
                    R.string.settings_assistant_action_new_call_desc),
            AssistantGestureAction.ASK_PANEL to
                (R.string.settings_assistant_action_ask_title to
                    R.string.settings_assistant_action_ask_desc),
            AssistantGestureAction.OPEN_LAST_SESSION to
                (R.string.settings_assistant_action_open_title to
                    R.string.settings_assistant_action_open_desc),
        )
    }

    val (currentTitle, currentDesc) =
        options.firstOrNull { it.first == action }?.second
            ?: (R.string.settings_assistant_action_resume_call_title to
                R.string.settings_assistant_action_resume_call_desc)

    SectionCard {
        Text(
            text = stringResource(R.string.settings_assistant_action_title),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = stringResource(currentTitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = stringResource(currentDesc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        OutlinedButton(
            onClick = { picking = true },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        ) {
            Text(stringResource(R.string.settings_assistant_action_pick))
        }
    }

    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(R.string.settings_assistant_action_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    options.forEach { (option, labels) ->
                        ListItem(
                            headlineContent = { Text(stringResource(labels.first)) },
                            supportingContent = { Text(stringResource(labels.second)) },
                            leadingContent = {
                                RadioButton(selected = option == action, onClick = null)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.RadioButton) {
                                    onActionChange(option)
                                    picking = false
                                },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {},
        )
    }
}
