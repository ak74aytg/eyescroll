package com.eyescroll.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eyescroll.Assistant
import com.eyescroll.Assistant.Phase

/** The box that floats over other apps and shows, live, what the assistant understood. Tap the text to correct it. */
@Composable
internal fun VoiceBox(
    state: Assistant.State,
    level: State<Float>,
    visible: Boolean,
    editing: Boolean,
    onEdit: () -> Unit,
    onSubmit: (String) -> Unit,
    onClose: () -> Unit,
    onAnswer: (Boolean) -> Unit
) = EyeScrollTheme(dark = true) {
    AnimatedVisibility(
        visible,
        enter = fadeIn() + scaleIn(spring(dampingRatio = 0.7f, stiffness = 500f), initialScale = 0.85f),
        exit = fadeOut() + scaleOut(targetScale = 0.92f)
    ) {
        Surface(
            Modifier.fillMaxWidth().padding(8.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 8.dp
        ) {
            Column(Modifier.animateContentSize().padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Eye(state.phase, level, Modifier.size(56.dp))
                    Spacer(Modifier.width(6.dp))
                    if (editing) Editor(state.heard, onSubmit, Modifier.weight(1f))
                    else Transcript(state, onEdit, Modifier.weight(1f))
                    IconButton(onClose) {
                        Icon(Icons.Default.Close, if (state.isBusy) "Stop the task" else "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                // A one-step plan would only repeat the request.
                AnimatedVisibility(state.isBusy && state.plan.size > 1 && !editing) {
                    PlanList(state.plan, Modifier.padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 4.dp))
                }
                AnimatedVisibility(state.phase == Phase.CONFIRMING && !editing) { Question(onAnswer) }
            }
        }
    }
}

@Composable
private fun Transcript(state: Assistant.State, onEdit: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val status = if (state.step > 0 && state.phase == Phase.WORKING) "Step ${state.step} · ${state.message}" else state.message
    Column(
        modifier.clip(MaterialTheme.shapes.small)
            .clickable(enabled = state.heard.isNotBlank(), onClickLabel = "Correct this text", onClick = onEdit)
            .heightIn(min = 48.dp).padding(4.dp),
        verticalArrangement = Arrangement.Center
    ) {
        if (state.heard.isNotBlank()) Text(
            state.heard,
            style = MaterialTheme.typography.titleMedium,
            color = if (state.heardIsFinal) colors.onBackground else colors.onBackground.copy(alpha = 0.72f),
            maxLines = 3, overflow = TextOverflow.Ellipsis
        )
        if (status.isNotBlank()) Text(
            status,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = if (state.heard.isBlank()) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            color = when (state.phase) {
                Phase.PROBLEM -> colors.error
                Phase.CONFIRMING -> colors.onTertiaryContainer
                else -> colors.primary
            },
            maxLines = 4, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun Question(onAnswer: (Boolean) -> Unit) = Column(Modifier.padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 4.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button({ onAnswer(false) }, Modifier.weight(1f).heightIn(min = 48.dp), colors = quietButtonColors()) { Text("Don't allow") }
        Button({ onAnswer(true) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Allow") }
    }
    Quiet("Or say the wake phrase, then “yes” or “no”.", Modifier.padding(top = 8.dp))
}

@Composable
private fun Editor(initial: String, onSubmit: (String) -> Unit, modifier: Modifier) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value, { value = it },
            Modifier.weight(1f).focusRequester(focus).padding(4.dp).semantics { contentDescription = "Your request" },
            textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onBackground),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (value.text.isNotBlank()) onSubmit(value.text) }),
            maxLines = 4
        )
        IconButton({ onSubmit(value.text) }, enabled = value.text.isNotBlank()) {
            Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = MaterialTheme.colorScheme.primary)
        }
    }
}
