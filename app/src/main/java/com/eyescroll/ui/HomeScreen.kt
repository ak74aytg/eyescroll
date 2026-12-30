package com.eyescroll.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eyescroll.Assistant
import com.eyescroll.Assistant.Phase

internal data class Setup(
    val accessibilityEnabled: Boolean,
    val accessibilityConnected: Boolean,
    val microphone: Boolean,
    val notifications: Boolean,
    /** False when this phone is known to disconnect the service in the background. */
    val staysConnected: Boolean,
    val reconnecting: Boolean = false
) {
    val ready get() = accessibilityConnected && microphone
}

@Composable
internal fun HomeScreen(
    state: Assistant.State,
    level: State<Float>,
    agentName: String,
    llmEnabled: Boolean,
    setup: Setup,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTalk: () -> Unit,
    onAsk: (String) -> Unit,
    onFixAccessibility: () -> Unit,
    onFixMicrophone: () -> Unit,
    onFixNotifications: () -> Unit,
    onFixAutostart: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPrivacy: () -> Unit
) {
    val running = state.phase != Phase.OFF
    Column(Modifier.padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val talkable = running && llmEnabled && state.phase != Phase.PREPARING
        Eye(
            state.phase, level,
            Modifier.size(228.dp).clickable(
                remember { MutableInteractionSource() }, indication = null, enabled = talkable || !running,
                onClickLabel = if (running) "Talk to $agentName" else "Start listening",
                onClick = { if (running) onTalk() else onStart() }
            )
        )
        // Fixed space so the page below never moves while speech comes in.
        Column(Modifier.fillMaxWidth().heightIn(min = 112.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AnimatedContent(
                headline(state, agentName),
                transitionSpec = { (fadeIn() + slideInVertically { it / 3 }) togetherWith (fadeOut() + slideOutVertically { -it / 3 }) },
                label = "headline"
            ) { text ->
                Text(
                    text, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                explanation(state, agentName, llmEnabled), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge,
                color = if (state.phase == Phase.OFF && state.message.isNotBlank()) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis
            )
        }
        AnimatedVisibility(state.headset.isNotBlank()) {
            Pill(
                "Listening through ${state.headset}", MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer, Modifier.padding(top = 8.dp)
            )
        }
        AnimatedVisibility(state.phase == Phase.PREPARING) {
            val progress = state.progress
            val bar = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            if (progress == null) LinearProgressIndicator(bar) else LinearProgressIndicator({ progress / 100f }, bar)
        }
        Spacer(Modifier.height(16.dp))

        AnimatedVisibility(!setup.ready || !setup.notifications || !setup.staysConnected) {
            Column {
                SetupPanel(setup, onFixAccessibility, onFixMicrophone, onFixNotifications, onFixAutostart)
                Spacer(Modifier.height(16.dp))
            }
        }

        if (running) BigButton("Stop listening", onStop, colors = quietButtonColors())
        else BigButton("Start listening", onStart, enabled = setup.ready)

        AnimatedVisibility(talkable) {
            Column {
                Spacer(Modifier.height(16.dp))
                AskField(agentName, onAsk)
            }
        }
        Spacer(Modifier.height(32.dp))
        Examples(agentName, llmEnabled, onOpenSettings)
        Spacer(Modifier.height(12.dp))
        TextButton(onOpenPrivacy, Modifier.heightIn(min = 48.dp)) { Text("Privacy policy") }
    }
}

private fun headline(state: Assistant.State, agentName: String) = when (state.phase) {
    Phase.OFF -> "Hands full? Just talk."
    Phase.PREPARING -> "Waking up"
    Phase.SLEEPING -> "Say “hey $agentName”"
    Phase.READY -> "Ready for a command"
    Phase.LISTENING -> "Listening"
    Phase.THINKING -> "Thinking"
    Phase.WORKING -> "On it"
    Phase.CONFIRMING -> "Is this OK?"
    Phase.DONE -> "Done"
    Phase.PROBLEM -> "That didn't work"
}

private fun explanation(state: Assistant.State, agentName: String, llmEnabled: Boolean) = when (state.phase) {
    Phase.OFF -> state.message.ifBlank { "Scroll, open apps and control your phone by voice." }
    Phase.PREPARING -> state.message + state.progress?.let { " · $it%" }.orEmpty()
    Phase.SLEEPING -> if (llmEnabled) "Then ask for anything, in your own words." else "Then say a command, like “scroll down”."
    Phase.READY -> if (llmEnabled) "Say “scroll down”, or “hey $agentName” for a bigger request." else "Say “scroll down”, or “bye $agentName” to pause."
    Phase.LISTENING -> state.heard.ifBlank { state.message }
    else -> listOf(state.heard.takeIf { it.isNotBlank() }?.let { "“$it”" }, state.message.takeIf { it.isNotBlank() })
        .filterNotNull().joinToString("\n")
}

@Composable
private fun SetupPanel(setup: Setup, onAccessibility: () -> Unit, onMicrophone: () -> Unit, onNotifications: () -> Unit, onAutostart: () -> Unit) =
    Panel(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Text("Finish setting up", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
        SetupRow(
            "Accessibility",
            when {
                setup.accessibilityConnected || !setup.accessibilityEnabled -> "Lets me scroll, tap and show the voice box."
                setup.reconnecting -> "Reconnecting. This takes a few seconds."
                else -> "Your phone disconnected me. Turn it off and on again."
            },
            setup.accessibilityConnected, onAccessibility, busy = setup.reconnecting
        )
        if (!setup.staysConnected) SetupRow(
            "Autostart", "Turn on EyeScroll in the list, so your phone stops disconnecting Accessibility.", false, onAutostart
        )
        SetupRow("Microphone", "Lets me hear you. Audio stays on this phone.", setup.microphone, onMicrophone)
        SetupRow("Notifications", "Optional. Shows when I'm listening.", setup.notifications, onNotifications)
    }

@Composable
private fun SetupRow(title: String, detail: String, done: Boolean, onFix: () -> Unit, busy: Boolean = false) {
    val color = MaterialTheme.colorScheme.onTertiaryContainer
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = color)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = color)
        }
        Spacer(Modifier.width(8.dp))
        AnimatedContent(done, label = title) { isDone ->
            if (isDone) Icon(Icons.Default.CheckCircle, "Done", Modifier.padding(10.dp).size(28.dp), tint = color)
            else TextButton(onFix, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = color)) { Text("Set up") }
        }
    }
}

@Composable
private fun AskField(agentName: String, onAsk: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val send = { if (text.isNotBlank()) { onAsk(text); text = "" } }
    OutlinedTextField(
        text, { text = it }, Modifier.fillMaxWidth(),
        placeholder = { Text("Or type a request to $agentName") },
        shape = MaterialTheme.shapes.medium, maxLines = 4,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
        trailingIcon = { IconButton(send, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Examples(agentName: String, llmEnabled: Boolean, onOpenSettings: () -> Unit) {
    val groups = listOf(
        "Move" to listOf("up", "down", "next reel", "previous", "swipe left", "swipe right", "back"),
        "Apps" to listOf("open Instagram", "close Instagram", "close all"),
        "Media" to listOf("play", "pause", "tap", "mute", "volume up", "volume down"),
        "Ask" to listOf(
            "hey $agentName, open YouTube and search for lo-fi", "hey $agentName, turn on dark mode",
            "hey $agentName, what's on this screen?"
        )
    )
    var selected by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth()) {
        Heading("What you can say")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.forEachIndexed { index, (name, _) ->
                FilterChip(selected == index, { selected = index }, { Text(name) })
            }
        }
        Spacer(Modifier.height(8.dp))
        Panel(Modifier.heightIn(min = 150.dp)) {
            AnimatedContent(selected, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "examples") { index ->
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups[index].second.forEach {
                            Pill(it, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    if (index == groups.lastIndex && !llmEnabled) {
                        Quiet("Full sentences need AI mode.", Modifier.padding(top = 12.dp))
                        TextButton(onOpenSettings) { Text("Set up AI mode") }
                    }
                }
            }
        }
    }
}
