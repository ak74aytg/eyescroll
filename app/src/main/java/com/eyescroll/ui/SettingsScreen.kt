package com.eyescroll.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.eyescroll.AccessibilityLink
import com.eyescroll.EyeScrollSettings
import com.eyescroll.EyeScrollSettings.Option
import com.eyescroll.VoiceModel

/** What the settings screen cannot do itself. */
internal class SettingsActions(
    /** Rebuild the recognizer after a change it cannot pick up live. */
    val applyVoiceSettings: () -> Unit,
    val applyHeadsetOption: () -> Unit,
    /** Turns AI mode on or off, asking for consent first when needed. */
    val setLlmEnabled: (Boolean) -> Unit,
    val testConnection: () -> Unit,
    val copyGrantCommand: () -> Unit,
    val say: (String) -> Unit
)

@Composable
internal fun SettingsScreen(agentName: String, llmEnabled: Boolean, testing: Boolean, onNameSaved: () -> Unit, actions: SettingsActions) =
    Column(Modifier.padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Heading("Settings")
        NamePanel(agentName, onNameSaved, actions)
        HearingPanel(actions)
        AiPanel(llmEnabled, testing, actions)
        CommandsPanel()
        ConnectionPanel(actions)
    }

@Composable
private fun NamePanel(agentName: String, onNameSaved: () -> Unit, actions: SettingsActions) = Panel {
    val context = LocalContext.current
    var name by remember(agentName) { mutableStateOf(agentName) }
    var invalid by remember { mutableStateOf(false) }
    Text("Wake phrase", style = MaterialTheme.typography.titleMedium)
    Quiet("Common first names are recognized best.")
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        name, { name = it; invalid = false }, Modifier.fillMaxWidth(), singleLine = true, prefix = { Text("hey ") },
        label = { Text("Assistant name") }, isError = invalid, shape = MaterialTheme.shapes.small,
        supportingText = if (invalid) { { Text("Use letters or numbers, up to 24 characters.") } } else null
    )
    Spacer(Modifier.height(8.dp))
    BigButton("Save name", {
        if (EyeScrollSettings.saveAgentName(context, name)) {
            onNameSaved()
            actions.applyVoiceSettings()
            actions.say("Saved")
        } else invalid = true
    }, enabled = name.isNotBlank() && name != agentName)
}

@Composable
private fun HearingPanel(actions: SettingsActions) = Panel {
    val context = LocalContext.current
    var model by remember { mutableStateOf(EyeScrollSettings.voiceModel(context)) }
    Text("How I hear you", style = MaterialTheme.typography.titleMedium)
    Quiet("If I often mishear you, try another voice. Each one downloads once.")
    Column(Modifier.selectableGroup().padding(top = 6.dp)) {
        VoiceModel.entries.forEach { choice ->
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .selectable(model == choice, role = Role.RadioButton) {
                        if (model != choice) {
                            model = choice
                            EyeScrollSettings.setVoiceModel(context, choice)
                            actions.applyVoiceSettings()
                        }
                    }.heightIn(min = 60.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(model == choice, onClick = null)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(choice.label, style = MaterialTheme.typography.labelLarge)
                    Quiet(choice.detail)
                }
            }
        }
    }
    HeadsetToggle(actions)
}

@Composable
private fun HeadsetToggle(actions: SettingsActions) {
    val context = LocalContext.current
    val option = Option.HEADSET_MICROPHONE
    var on by remember { mutableStateOf(EyeScrollSettings.isOptionEnabled(context, option)) }
    ToggleRow(option.label, option.detail, on) {
        on = it
        EyeScrollSettings.setOptionEnabled(context, option, it)
        actions.applyHeadsetOption()
    }
}

private val providers = listOf(
    "OpenAI" to "https://api.openai.com/v1/chat/completions",
    "Gemini" to "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
    "Groq" to "https://api.groq.com/openai/v1/chat/completions",
    "OpenRouter" to "https://openrouter.ai/api/v1/chat/completions"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiPanel(llmEnabled: Boolean, testing: Boolean, actions: SettingsActions) = Panel {
    val context = LocalContext.current
    val saved = remember { EyeScrollSettings.llmConfig(context) }
    var endpoint by remember { mutableStateOf(saved.endpoint) }
    var model by remember { mutableStateOf(saved.model) }
    var key by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(saved.apiKey.isNotBlank()) }

    ToggleRow("AI mode", "Ask for anything in your own words, after the wake phrase.", llmEnabled, onChange = actions.setLlmEnabled)
    Option.entries.filter { it != Option.HEADSET_MICROPHONE }.forEach { option ->
        var on by remember { mutableStateOf(EyeScrollSettings.isOptionEnabled(context, option)) }
        ToggleRow(option.label, option.detail, on, enabled = llmEnabled) {
            on = it
            EyeScrollSettings.setOptionEnabled(context, option, it)
            if (option == Option.PHONE_RECOGNIZER) actions.applyVoiceSettings()
        }
    }
    Expandable("AI provider", if (hasKey && model.isNotBlank()) model else "Not connected yet") {
        Quiet("Pick a provider, or paste any OpenAI-compatible chat completions address.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            providers.forEach { (name, url) -> AssistChip({ endpoint = url }, { Text(name) }) }
        }
        val badEndpoint = endpoint.isNotBlank() && !endpoint.trim().startsWith("https://", ignoreCase = true)
        OutlinedTextField(
            endpoint, { endpoint = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Address") }, isError = badEndpoint,
            supportingText = if (badEndpoint) { { Text("Must start with https://") } } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), shape = MaterialTheme.shapes.small
        )
        OutlinedTextField(
            model, { model = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("Model name") },
            shape = MaterialTheme.shapes.small
        )
        OutlinedTextField(
            key, { key = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
            label = { Text(if (hasKey) "API key saved · type to replace" else "API key") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), shape = MaterialTheme.shapes.small
        )
        Spacer(Modifier.height(12.dp))
        BigButton(if (testing) "Checking the connection" else "Save and test", {
            if (EyeScrollSettings.saveLlmConfig(context, endpoint, model, key)) {
                hasKey = EyeScrollSettings.hasSavedApiKey(context)
                key = ""
                actions.testConnection()
            } else actions.say("Could not encrypt and save the API key")
        }, enabled = !testing && endpoint.isNotBlank() && !badEndpoint && model.isNotBlank() && (hasKey || key.isNotBlank()))
        if (hasKey) TextButton({
            EyeScrollSettings.clearApiKey(context)
            hasKey = false
            if (llmEnabled) actions.setLlmEnabled(false)
            actions.say("API key removed")
        }) { Text("Remove saved key", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun CommandsPanel() = Panel {
    val context = LocalContext.current
    val enabled = remember {
        mutableStateMapOf<String, Boolean>().apply {
            EyeScrollSettings.commandOptions.forEach { (key, _) -> put(key, EyeScrollSettings.isCommandEnabled(context, key)) }
        }
    }
    val (ai, direct) = EyeScrollSettings.commandOptions.partition { it.second.endsWith(AI_SUFFIX) }
    listOf("Voice commands" to direct, "What AI mode may do" to ai).forEach { (title, options) ->
        Expandable(title, "${options.count { enabled[it.first] == true }} of ${options.size} on") {
            options.forEach { (key, label) ->
                ToggleRow(label.removeSuffix(AI_SUFFIX), "", enabled[key] == true) {
                    enabled[key] = it
                    EyeScrollSettings.setCommandEnabled(context, key, it)
                }
            }
        }
    }
}

/** Some phones, Xiaomi's above all, drop the accessibility service whenever they close the app. */
@Composable
private fun ConnectionPanel(actions: SettingsActions) = Panel {
    val context = LocalContext.current
    val lastShutdown = remember { AccessibilityLink.lastShutdown(context) }
    val canRepair = remember { AccessibilityLink.canRepair(context) }
    Expandable("Staying connected", if (canRepair) "Automatic repair is on" else "If Accessibility keeps disconnecting") {
        if (AccessibilityLink.isXiaomi) {
            val allowed = remember { AccessibilityLink.autostartAllowed(context) }
            Text("1. Allow Autostart" + when (allowed) { true -> " · on"; false -> " · off"; null -> "" }, style = MaterialTheme.typography.labelLarge)
            Quiet("Without it, HyperOS won't let Android reconnect me after closing the app. This matters most.")
            TextButton({ AccessibilityLink.openAutostart(context) }) { Text("Open Autostart") }
        }
        Text(if (AccessibilityLink.isXiaomi) "2. Remove battery limits" else "Remove battery limits", style = MaterialTheme.typography.labelLarge)
        Quiet("In App info, open Battery and choose “No restrictions” or “Unrestricted”.")
        TextButton({ AccessibilityLink.openAppInfo(context) }) { Text("Open App info") }
        Text("Automatic repair" + if (canRepair) " · on" else "", style = MaterialTheme.typography.labelLarge)
        if (canRepair) Quiet("If Accessibility disconnects, I switch it off and on for you when you open the app.")
        else {
            Quiet(
                "Optional, needs a computer once. This command lets me switch Accessibility off and on myself. It also allows " +
                    "changing other protected phone settings, which I never do. On Xiaomi, first turn on “USB debugging (Security settings)”."
            )
            Text(AccessibilityLink.grantCommand(context), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            TextButton(actions.copyGrantCommand) { Text("Copy command") }
        }
        if (lastShutdown != null) Quiet("Last time I was closed: $lastShutdown", Modifier.padding(top = 8.dp))
    }
}

private const val AI_SUFFIX = " (LLM)"
