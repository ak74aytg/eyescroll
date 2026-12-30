package com.eyescroll.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eyescroll.PlanStep

/** A full-width button that gives slightly under the finger. */
@Composable
internal fun BigButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors()
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "press")
    Button(
        onClick = onClick, enabled = enabled, colors = colors, interactionSource = interaction,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).graphicsLayer { scaleX = scale; scaleY = scale }
    ) { Text(label, style = MaterialTheme.typography.labelLarge) }
}

@Composable
internal fun quietButtonColors() = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface
)

@Composable
internal fun Panel(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surface, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = color) {
        Column(Modifier.padding(18.dp), content = content)
    }

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground
)

@Composable
internal fun Quiet(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
)

/** The whole row is the switch, so it is an easy target and one stop for TalkBack. */
@Composable
internal fun ToggleRow(label: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 56.dp).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        if (detail.isNotEmpty()) Quiet(detail)
    }
    Spacer(Modifier.width(12.dp))
    Switch(checked, onCheckedChange = null, enabled = enabled)
}

@Composable
internal fun Expandable(title: String, detail: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "arrow")
    Column {
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .heightIn(min = 56.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Quiet(detail)
            }
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.graphicsLayer { rotationZ = turn })
        }
        AnimatedVisibility(open) { Column(content = content) }
    }
}

@Composable
internal fun Pill(text: String, background: Color, content: Color, modifier: Modifier = Modifier) =
    Box(modifier.clip(MaterialTheme.shapes.small).background(background).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = content)
    }

internal enum class Mark { TODO, ACTIVE, DONE, PROBLEM }

/** The agent's plan as a checklist. */
@Composable
internal fun PlanList(plan: List<PlanStep>, modifier: Modifier = Modifier) = Column(modifier) {
    plan.forEach { step ->
        when (step.state) {
            PlanStep.State.DONE -> MarkedLine(Mark.DONE, step.goal, "Done")
            PlanStep.State.ACTIVE -> MarkedLine(Mark.ACTIVE, step.goal, "In progress")
            PlanStep.State.TODO -> MarkedLine(Mark.TODO, step.goal, "Not started")
        }
    }
}

/** A line with a status mark. [description] says the mark in words for TalkBack. */
@Composable
internal fun MarkedLine(mark: Mark, text: String, description: String, detail: String = "") {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(
        when (mark) {
            Mark.TODO -> colors.outline
            Mark.ACTIVE, Mark.DONE -> colors.primary
            Mark.PROBLEM -> colors.error
        }, label = "mark"
    )
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) { stateDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            when (mark) {
                Mark.DONE -> Icon(Icons.Default.CheckCircle, null, tint = color)
                Mark.PROBLEM -> Icon(Icons.Default.Warning, null, tint = color)
                Mark.ACTIVE -> Box(Modifier.size(12.dp).background(color, CircleShape))
                Mark.TODO -> Box(Modifier.size(12.dp).border(2.dp, color, CircleShape))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (mark == Mark.TODO || mark == Mark.DONE) colors.onSurfaceVariant else colors.onSurface
            )
            if (detail.isNotEmpty()) Quiet(detail)
        }
    }
}
