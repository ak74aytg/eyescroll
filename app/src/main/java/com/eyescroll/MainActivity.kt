package com.eyescroll

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.eyescroll.ui.ActivityScreen
import com.eyescroll.ui.EyeScrollTheme
import com.eyescroll.ui.HomeScreen
import com.eyescroll.ui.SettingsActions
import com.eyescroll.ui.SettingsScreen
import com.eyescroll.ui.Setup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private enum class Tab(val label: String, val icon: ImageVector) {
        HOME("Home", Icons.Default.Home),
        ACTIVITY("Activity", Icons.AutoMirrored.Filled.List),
        SETTINGS("Settings", Icons.Default.Settings)
    }

    private class Question(val title: String, val text: String, val accept: String, val onAccept: () -> Unit)

    private var setup by mutableStateOf(Setup(false, false, false, false, false))
    private var agentName by mutableStateOf("")
    private var llmEnabled by mutableStateOf(false)
    private var testing by mutableStateOf(false)
    private var question by mutableStateOf<Question?>(null)
    private val snackbar = SnackbarHostState()

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refresh()
        if (!granted) lifecycleScope.launch {
            // Android stops asking after two refusals, so point to the place where it can still be changed.
            if (snackbar.showSnackbar("You can allow this in app settings", "Open") == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refresh()
        setContent { EyeScrollTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        AccessibilityLink.heal(this)
    }

    @Composable
    private fun App() {
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        val state by Assistant.state.collectAsStateWithLifecycle()
        val level = Assistant.level.collectAsStateWithLifecycle()
        val connected by ScrollAccessibilityService.connected.collectAsStateWithLifecycle()
        val reconnecting by AccessibilityLink.reconnecting.collectAsStateWithLifecycle()
        BackHandler(tab != Tab.HOME) { tab = Tab.HOME }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    Tab.entries.forEach {
                        NavigationBarItem(tab == it, { tab = it }, icon = { Icon(it.icon, null) }, label = { Text(it.label) })
                    }
                }
            }
        ) { bars ->
            AnimatedContent(
                tab,
                transitionSpec = {
                    val side = if (targetState > initialState) 1 else -1
                    (fadeIn() + slideInHorizontally { side * it / 12 }) togetherWith fadeOut()
                },
                label = "tab"
            ) { shown ->
                val padding = PaddingValues(top = bars.calculateTopPadding() + 20.dp, bottom = bars.calculateBottomPadding() + 24.dp)
                if (shown == Tab.ACTIVITY) {
                    val sessions by AgentConsoleStore.feed.collectAsStateWithLifecycle()
                    val recordings by Recordings.count.collectAsStateWithLifecycle()
                    ActivityScreen(sessions, recordings, AgentConsoleStore::clear, ::shareRecording, ::confirmDeleteRecordings, padding)
                } else Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(padding)) {
                    if (shown == Tab.HOME) HomeScreen(
                        state, level, agentName, llmEnabled, setup.copy(accessibilityConnected = connected, reconnecting = reconnecting),
                        onStart = { withAccessibilityDisclosure(::startListening) },
                        onStop = { VoiceScrollService.stop(this@MainActivity) },
                        onTalk = { Assistant.controls?.listen() },
                        onAsk = { Assistant.controls?.submit(it) },
                        onFixAccessibility = { withAccessibilityDisclosure { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } },
                        onFixMicrophone = { permission.launch(Manifest.permission.RECORD_AUDIO) },
                        onFixNotifications = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        onFixAutostart = { AccessibilityLink.openAutostart(this@MainActivity) },
                        onOpenSettings = { tab = Tab.SETTINGS },
                        onOpenPrivacy = { startActivity(Intent(this@MainActivity, PrivacyPolicyActivity::class.java)) }
                    ) else SettingsScreen(
                        agentName, llmEnabled, testing, onNameSaved = ::refresh,
                        actions = SettingsActions(VoiceScrollService::applySettings, VoiceScrollService::applyHeadsetOption, ::changeLlm, ::testConnection, ::copyGrantCommand, ::say)
                    )
                }
            }
        }
        question?.let { asked ->
            AlertDialog(
                onDismissRequest = { question = null },
                title = { Text(asked.title) },
                text = { Text(asked.text, Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton({ question = null; asked.onAccept() }) { Text(asked.accept) } },
                dismissButton = { TextButton({ question = null }) { Text("Not now") } }
            )
        }
    }

    private fun shareRecording(name: String?) {
        val intent = Recordings.shareIntent(this, name)
        if (intent == null) say("That recording is gone") else startActivity(intent)
    }

    private fun confirmDeleteRecordings() {
        question = Question("Delete all recordings?", "This removes the JSON files from this phone. Copies you shared stay where you sent them.", "Delete") {
            Recordings.deleteAll(this)
            AgentConsoleStore.forgetRecordings()
        }
    }

    private fun refresh() {
        Recordings.refresh(this)
        agentName = EyeScrollSettings.agentName(this).split(' ').joinToString(" ") { it.replaceFirstChar(Char::titlecase) }
        llmEnabled = EyeScrollSettings.isLlmEnabled(this)
        setup = Setup(
            accessibilityEnabled = AccessibilityLink.isEnabled(this),
            accessibilityConnected = ScrollAccessibilityService.isConnected(),
            microphone = isGranted(Manifest.permission.RECORD_AUDIO),
            notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || isGranted(Manifest.permission.POST_NOTIFICATIONS),
            staysConnected = !AccessibilityLink.needsAutostart(this)
        )
    }

    private fun isGranted(name: String) = ContextCompat.checkSelfPermission(this, name) == PackageManager.PERMISSION_GRANTED

    private fun copyGrantCommand() {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("EyeScroll command", AccessibilityLink.grantCommand(this)))
        say("Copied. Run it on a computer connected to this phone.")
    }

    private fun startListening() {
        refresh()
        if (setup.ready) VoiceScrollService.start(this)
    }

    private fun changeLlm(enable: Boolean) {
        if (!enable) return applyLlm(false)
        val config = EyeScrollSettings.llmConfig(this)
        if (!config.endpoint.startsWith("https://", ignoreCase = true) || config.model.isBlank() || config.apiKey.isBlank()) {
            say("Connect an AI provider below first")
            return
        }
        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        if (preferences.getBoolean(LLM_DATA_DISCLOSURE_ACCEPTED, false)) return applyLlm(true)
        question = Question(
            "Share requests with your AI provider?",
            "For full-sentence requests, EyeScroll sends what it heard (including alternative transcriptions, additions, and your last three requests with their results), and a description of the current screen: visible labels, element types, coordinates and hierarchy. It goes to the HTTPS provider you configured, and may be sent at a short pause while you are still speaking. Planned actions with a lasting effect, such as sending or paying, are sent again for review. Text you ask it to type is sent too. Notes from earlier screens in the same request, and the final screen, are sent to check the result. Audio and screenshots are never sent. The provider may keep this data under its own policy.",
            "Turn on AI mode"
        ) {
            preferences.edit().putBoolean(LLM_DATA_DISCLOSURE_ACCEPTED, true).apply()
            applyLlm(true)
        }
    }

    private fun applyLlm(enabled: Boolean) {
        EyeScrollSettings.setLlmEnabled(this, enabled)
        llmEnabled = enabled
        VoiceScrollService.applySettings()
    }

    private fun testConnection() {
        testing = true
        val config = EyeScrollSettings.llmConfig(this)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { LlmCommandAgent(config).checkConnection() } }
            testing = false
            say(result.fold({ "Connected" }, { it.message?.take(160) ?: "Could not reach the provider" }))
        }
    }

    private fun say(text: String) {
        lifecycleScope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    private fun withAccessibilityDisclosure(onAccepted: () -> Unit) {
        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        if (preferences.getBoolean(ACCESSIBILITY_DISCLOSURE_ACCEPTED, false)) return onAccepted()
        question = Question("Why EyeScroll needs Accessibility", getString(R.string.accessibility_disclosure), "Continue") {
            preferences.edit().putBoolean(ACCESSIBILITY_DISCLOSURE_ACCEPTED, true).apply()
            onAccepted()
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "eyescroll_preferences"
        const val ACCESSIBILITY_DISCLOSURE_ACCEPTED = "accessibility_disclosure_accepted_v2"
        // v3: requests now also carry alternative transcriptions and recent requests.
        const val LLM_DATA_DISCLOSURE_ACCEPTED = "llm_data_disclosure_accepted_v3"
    }
}
