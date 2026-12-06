package com.eyescroll

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {
    private lateinit var screenHost: FrameLayout
    private lateinit var navigationBar: LinearLayout
    private lateinit var setupStatus: TextView
    private lateinit var setupDetails: TextView
    private lateinit var voiceStatus: TextView
    private var selectedScreen = Screen.HOME
    private var endpointField: EditText? = null
    private var modelField: EditText? = null
    private var apiKeyField: EditText? = null
    private var apiKeyState: TextView? = null

    private enum class Screen { HOME, CONSOLE, SETTINGS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(COLOR_CREAM)
        window.statusBarColor = COLOR_CREAM
        window.navigationBarColor = COLOR_CREAM
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = true
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val shell = FrameLayout(this)
        screenHost = FrameLayout(this)
        shell.addView(screenHost, FrameLayout.LayoutParams(-1, -1))
        navigationBar = createNavigationBar()
        val navParams = FrameLayout.LayoutParams(-1, 68.dp, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = 24.dp
            rightMargin = 24.dp
            bottomMargin = 12.dp
        }
        shell.addView(navigationBar, navParams)
        ViewCompat.setOnApplyWindowInsetsListener(shell) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        setContentView(shell)
        ViewCompat.requestApplyInsets(shell)
        showScreen(Screen.HOME)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectedScreen != Screen.HOME) showScreen(Screen.HOME) else finish()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (selectedScreen == Screen.HOME && ::setupStatus.isInitialized) updateSetupStatus()
        if (selectedScreen == Screen.CONSOLE) showScreen(Screen.CONSOLE)
    }

    private fun showScreen(screen: Screen) {
        selectedScreen = screen
        screenHost.removeAllViews()
        val content = when (screen) {
            Screen.HOME -> buildHomeScreen()
            Screen.CONSOLE -> buildConsoleScreen()
            Screen.SETTINGS -> buildSettingsScreen()
        }
        val scroller = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
            addView(content)
        }
        screenHost.addView(scroller, FrameLayout.LayoutParams(-1, -1))
        updateNavigationSelection()
        if (screen == Screen.HOME) updateSetupStatus()
    }

    private fun buildHomeScreen(): LinearLayout {
        val content = pageContent()
        content.addView(text("E Y E S C R O L L", 13f, COLOR_TEAL, bold = true))
        content.addView(space(16))
        content.addView(text("A little more\nhands-free.", 36f, COLOR_INK, bold = true))
        content.addView(space(8))
        content.addView(text("Your voice can move through the screen while your hands are busy.", 16f, COLOR_MUTED))
        content.addView(space(22))

        val statusCard = card(COLOR_YELLOW)
        statusCard.addView(text("YOUR SETUP", 12f, COLOR_INK, bold = true))
        setupStatus = text("Checking your setup…", 21f, COLOR_INK, bold = true).apply { setPadding(0, 8.dp, 0, 5.dp) }
        setupDetails = text("", 14f, COLOR_INK)
        voiceStatus = text("Voice service is stopped", 14f, COLOR_INK).apply { setPadding(0, 12.dp, 0, 0) }
        statusCard.addView(setupStatus)
        statusCard.addView(setupDetails)
        statusCard.addView(voiceStatus)
        content.addView(statusCard)
        content.addView(space(14))

        content.addView(actionButton("Start voice scrolling", primary = true) {
            withAccessibilityDisclosure { startVoiceScrolling() }
        })
        content.addView(space(10))
        content.addView(actionButton("Stop voice scrolling", tint = COLOR_SALMON) {
            stopService(Intent(this, VoiceScrollService::class.java))
            updateSetupStatus()
        })
        content.addView(space(22))

        content.addView(sectionTitle("Make it yours"))
        content.addView(space(10))
        val wakeCard = card(COLOR_SURFACE)
        wakeCard.addView(text("YOUR WAKE PHRASE", 12f, COLOR_TEAL, bold = true))
        wakeCard.addView(text("Hey ${displayAgentName(EyeScrollSettings.agentName(this))}", 22f, COLOR_INK, bold = true).apply {
            setPadding(0, 6.dp, 0, 3.dp)
        })
        wakeCard.addView(text("Say this before a command. Open Settings to change the name or choose which commands are active.", 14f, COLOR_MUTED))
        content.addView(wakeCard)
        content.addView(space(22))

        content.addView(sectionTitle("Try a command"))
        content.addView(space(10))
        val commands = card(COLOR_SURFACE)
        commands.addView(commandRow("MOVE", "up · down · left · right"))
        commands.addView(divider())
        commands.addView(commandRow("TAP", "tap · play · pause · stop · start"))
        commands.addView(divider())
        commands.addView(commandRow("NAVIGATE", "back · open [app] · close [app] · close all"))
        commands.addView(divider())
        commands.addView(commandRow("AUDIO", "mute · volume up · volume down"))
        commands.addView(text("Say “bye ${EyeScrollSettings.agentName(this)}” to pause commands.", 13f, COLOR_MUTED).apply {
            setPadding(0, 12.dp, 0, 0)
        })
        content.addView(commands)
        content.addView(space(22))

        content.addView(sectionTitle("Quick gesture check"))
        content.addView(space(10))
        val tests = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tests.addView(actionButton("Swipe up", tint = COLOR_SURFACE) {
            withAccessibilityDisclosure { ScrollAccessibilityService.scrollDown() }
        }, LinearLayout.LayoutParams(0, 52.dp, 1f))
        tests.addView(space(10, horizontal = true))
        tests.addView(actionButton("Swipe down", tint = COLOR_SURFACE) {
            withAccessibilityDisclosure { ScrollAccessibilityService.scrollUp() }
        }, LinearLayout.LayoutParams(0, 52.dp, 1f))
        content.addView(tests)
        content.addView(space(14))
        content.addView(actionButton("Set up or reconnect Accessibility", tint = COLOR_SURFACE) {
            withAccessibilityDisclosure { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        content.addView(space(8))
        content.addView(text("Privacy policy", 14f, COLOR_TEAL, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = 44.dp
            setOnClickListener { startActivity(Intent(this@MainActivity, PrivacyPolicyActivity::class.java)) }
        })
        return content
    }

    private fun buildConsoleScreen(): LinearLayout {
        val content = pageContent()
        content.addView(text("LLM CONSOLE", 13f, COLOR_TEAL, bold = true))
        content.addView(space(14))
        content.addView(text("Your agent’s replies.", 32f, COLOR_INK, bold = true))
        content.addView(space(8))
        content.addView(text("See the planner and safety-review responses for each LLM request. This console stays on this device and clears when EyeScroll’s process is closed.", 14f, COLOR_MUTED))
        content.addView(space(16))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(actionButton("Refresh", tint = COLOR_SURFACE) {
            showScreen(Screen.CONSOLE)
        }, LinearLayout.LayoutParams(0, 50.dp, 1f))
        controls.addView(space(10, horizontal = true))
        controls.addView(actionButton("Clear console", tint = COLOR_SALMON) {
            AgentConsoleStore.clear()
            showScreen(Screen.CONSOLE)
        }, LinearLayout.LayoutParams(0, 50.dp, 1f))
        content.addView(controls)
        content.addView(space(16))

        val sessions = AgentConsoleStore.snapshot()
        if (sessions.isEmpty()) {
            val emptyCard = card(COLOR_SURFACE)
            emptyCard.addView(text("No LLM requests yet", 17f, COLOR_INK, bold = true))
            emptyCard.addView(text("Turn on LLM support in Settings, then say a complex request after your wake phrase. Direct commands handled by EyeScroll stay local and do not appear here.", 14f, COLOR_MUTED).apply {
                setPadding(0, 7.dp, 0, 0)
            })
            content.addView(emptyCard)
        } else {
            sessions.forEach { session ->
                val sessionCard = card(COLOR_SURFACE)
                sessionCard.addView(text(DateFormat.getDateTimeInstance().format(Date(session.startedAtMillis)), 12f, COLOR_TEAL, bold = true))
                sessionCard.addView(space(6))
                sessionCard.addView(text("YOU ASKED", 11f, COLOR_CORAL, bold = true))
                sessionCard.addView(consoleBody(session.request, 15f, COLOR_INK, bold = true))
                session.replies.forEach { reply ->
                    sessionCard.addView(space(12))
                    sessionCard.addView(text(reply.phase.uppercase(), 11f, COLOR_TEAL, bold = true))
                    sessionCard.addView(consoleBody(reply.text, 13f, COLOR_INK))
                }
                if (session.replies.isEmpty()) {
                    sessionCard.addView(space(8))
                    sessionCard.addView(text("Waiting for the LLM response…", 13f, COLOR_MUTED))
                }
                content.addView(sessionCard)
                content.addView(space(12))
            }
        }
        return content
    }

    private fun consoleBody(value: String, size: Float, color: Int, bold: Boolean = false) = text(value, size, color, bold).apply {
        setTextIsSelectable(true)
        setPadding(0, 4.dp, 0, 0)
    }

    private fun buildSettingsScreen(): LinearLayout {
        val content = pageContent()
        content.addView(text("SETTINGS", 13f, COLOR_TEAL, bold = true))
        content.addView(space(14))
        content.addView(text("Make EyeScroll\nyours.", 34f, COLOR_INK, bold = true))
        content.addView(space(8))
        content.addView(text("Choose your wake phrase, voice commands, and optional AI provider.", 15f, COLOR_MUTED))
        content.addView(space(22))

        content.addView(sectionTitle("Wake phrase"))
        content.addView(space(10))
        val wakeCard = card(COLOR_SURFACE)
        wakeCard.addView(text("Choose a short name for your assistant. You will say “hey [name]” to start and “bye [name]” to pause.", 14f, COLOR_MUTED))
        val wakeField = editField("Assistant name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
            setText(EyeScrollSettings.agentName(this@MainActivity))
        }
        wakeCard.addView(space(12))
        wakeCard.addView(wakeField)
        wakeCard.addView(space(10))
        wakeCard.addView(actionButton("Save wake phrase", primary = true) {
            if (EyeScrollSettings.saveAgentName(this, wakeField.text.toString())) {
                Toast.makeText(this, "Saved. Restart voice scrolling to apply the new phrase.", Toast.LENGTH_LONG).show()
            } else {
                wakeField.error = "Enter a name using letters or numbers (up to 24 characters)."
            }
        })
        content.addView(wakeCard)
        content.addView(space(22))

        content.addView(sectionTitle("Enabled commands"))
        content.addView(space(4))
        content.addView(text("Changes are saved automatically.", 13f, COLOR_MUTED))
        content.addView(space(10))
        EyeScrollSettings.commandOptions.forEach { (key, label) ->
            val description = when (key) {
                EyeScrollSettings.COMMAND_TAP -> "Tap the center of the screen."
                EyeScrollSettings.COMMAND_PLAY, EyeScrollSettings.COMMAND_PAUSE,
                EyeScrollSettings.COMMAND_STOP, EyeScrollSettings.COMMAND_START -> "This word triggers a center-screen tap."
                EyeScrollSettings.COMMAND_SCREEN_INTERACTION -> "Allows the LLM to tap or activate a visible screen element."
                EyeScrollSettings.COMMAND_LONG_PRESS -> "Allows the LLM to press a visible control longer."
                EyeScrollSettings.COMMAND_TEXT_INPUT -> "Allows the LLM to enter text in an app field."
                EyeScrollSettings.COMMAND_SCROLL_CONTAINER -> "Allows the LLM to scroll a detected app list or page."
                EyeScrollSettings.COMMAND_DRAG -> "Allows the LLM to drag a slider or other screen control."
                EyeScrollSettings.COMMAND_SYSTEM_NAVIGATION -> "Allows the LLM to open system panels and Recents."
                EyeScrollSettings.COMMAND_CLOSE_ALL -> "Returns to Home; Android keeps background apps."
                else -> "Allow the voice command “${label.lowercase()}”."
            }
            content.addView(commandToggle(key, label, description))
            content.addView(space(8))
        }
        content.addView(space(14))

        content.addView(sectionTitle("Optional LLM"))
        content.addView(space(10))
        val llmCard = card(COLOR_YELLOW)
        llmCard.addView(text("Use an LLM for complex spoken requests", 18f, COLOR_INK, bold = true))
        llmCard.addView(text("Direct commands stay on-device. For complex requests, EyeScroll sends the spoken request and a compact accessibility tree (visible labels, element types, coordinates, and parent-child structure) to your configured provider as it plans each step. Each proposed action and its target context is sent separately for safety review. Text needed for a form you explicitly ask it to fill is also sent. It never sends audio or screenshots.", 13f, COLOR_INK).apply {
            setPadding(0, 8.dp, 0, 12.dp)
        })
        val llmSwitch = SwitchCompat(this).apply {
            text = "Enable LLM commands"
            textSize = 15f
            setTextColor(COLOR_INK)
            isChecked = EyeScrollSettings.isLlmEnabled(this@MainActivity)
            thumbTintList = ColorStateList.valueOf(COLOR_TEAL)
            trackTintList = ColorStateList.valueOf(COLOR_SALMON)
            setOnCheckedChangeListener { button, enabled ->
                if (enabled) {
                    val savedConfig = EyeScrollSettings.llmConfig(this@MainActivity)
                    if (!savedConfig.endpoint.startsWith("https://", ignoreCase = true) ||
                        savedConfig.model.isBlank() || savedConfig.apiKey.isBlank()
                    ) {
                        button.isChecked = false
                        Toast.makeText(this@MainActivity, "Save an HTTPS endpoint, model, and API key first.", Toast.LENGTH_LONG).show()
                        return@setOnCheckedChangeListener
                    }
                }
                if (enabled && !getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
                        .getBoolean(LLM_DATA_DISCLOSURE_ACCEPTED, false)
                ) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Allow optional LLM processing?")
                        .setMessage("For complex tasks, EyeScroll sends your spoken request and a compact accessibility tree with visible labels, element types, coordinates, and hierarchy to the HTTPS provider you configure. It sends each proposed action and its target context for a separate review. If you ask it to fill a form, the text you requested may be sent too. It sends no audio or screenshots. The provider may retain submitted data under its own policy.")
                        .setNegativeButton("Keep disabled") { _, _ -> button.isChecked = false }
                        .setPositiveButton("Enable LLM") { _, _ ->
                            getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE).edit()
                                .putBoolean(LLM_DATA_DISCLOSURE_ACCEPTED, true).apply()
                            EyeScrollSettings.setLlmEnabled(this@MainActivity, true)
                            notifyLlmRestartIfNeeded()
                        }
                        .setOnCancelListener { button.isChecked = false }
                        .show()
                } else {
                    EyeScrollSettings.setLlmEnabled(this@MainActivity, enabled)
                    notifyLlmRestartIfNeeded()
                }
            }
        }
        llmCard.addView(llmSwitch)
        content.addView(llmCard)
        content.addView(space(10))

        val config = EyeScrollSettings.llmConfig(this)
        val configCard = card(COLOR_SURFACE)
        configCard.addView(text("Provider connection", 17f, COLOR_INK, bold = true))
        configCard.addView(text("Enter the full HTTPS OpenAI-compatible chat-completions URL, including /chat/completions.", 13f, COLOR_MUTED).apply {
            setPadding(0, 5.dp, 0, 12.dp)
        })
        endpointField = editField("Full provider endpoint URL", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply {
            setText(config.endpoint)
        }
        modelField = editField("Model name", InputType.TYPE_CLASS_TEXT).apply { setText(config.model) }
        apiKeyField = editField("API key (stored encrypted)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            transformationMethod = PasswordTransformationMethod.getInstance()
            hint = if (config.apiKey.isNotBlank()) "Saved securely · enter to replace" else "Enter provider API key"
        }
        apiKeyState = text(if (config.apiKey.isNotBlank()) "API key is stored in Android Keystore encrypted storage." else "No API key saved yet.", 12f, COLOR_MUTED)
        configCard.addView(endpointField)
        configCard.addView(space(9))
        configCard.addView(modelField)
        configCard.addView(space(9))
        configCard.addView(apiKeyField)
        configCard.addView(space(8))
        configCard.addView(apiKeyState)
        configCard.addView(space(12))
        configCard.addView(actionButton("Save provider settings", primary = true) { saveLlmSettings() })
        configCard.addView(space(8))
        configCard.addView(actionButton("Clear saved API key", tint = COLOR_SALMON) {
            EyeScrollSettings.clearApiKey(this)
            apiKeyField?.text?.clear()
            apiKeyField?.hint = "Enter provider API key"
            apiKeyState?.text = "API key removed from this device."
        })
        content.addView(configCard)
        content.addView(space(18))
        content.addView(text("LLM safety limits", 16f, COLOR_INK, bold = true))
        content.addView(space(5))
        content.addView(text("The agent uses Android Accessibility actions and honors the command switches above. Actions that fail review or target a screen element that has changed are stopped. The Console tab shows its LLM replies for this app session.", 13f, COLOR_MUTED))
        content.addView(space(16))
        return content
    }

    private fun saveLlmSettings() {
        val endpoint = endpointField?.text?.toString()?.trim().orEmpty()
        val model = modelField?.text?.toString()?.trim().orEmpty()
        val key = apiKeyField?.text?.toString().orEmpty()
        if (!endpoint.startsWith("https://", ignoreCase = true)) {
            endpointField?.error = "Use a secure HTTPS endpoint."
            return
        }
        if (model.isBlank()) {
            modelField?.error = "Enter a provider model name."
            return
        }
        if (!EyeScrollSettings.saveLlmConfig(this, endpoint, model, key)) {
            Toast.makeText(this, "Could not encrypt and save the API key.", Toast.LENGTH_LONG).show()
            return
        }
        apiKeyField?.text?.clear()
        apiKeyField?.hint = "Saved securely · enter to replace"
        apiKeyState?.text = if (EyeScrollSettings.hasSavedApiKey(this)) {
            "API key is stored in Android Keystore encrypted storage."
        } else {
            "No API key saved yet. Enter a key before using the LLM."
        }
        Toast.makeText(this, "Provider settings saved on this device.", Toast.LENGTH_SHORT).show()
    }

    private fun notifyLlmRestartIfNeeded() {
        if (VoiceScrollService.currentStatus != "Voice scrolling stopped") {
            Toast.makeText(this, "Restart voice scrolling to apply the LLM recognition mode.", Toast.LENGTH_LONG).show()
        }
    }

    private fun commandToggle(key: String, label: String, description: String): View {
        val row = card(COLOR_SURFACE)
        val toggle = SwitchCompat(this).apply {
            text = label
            textSize = 15f
            setTextColor(COLOR_INK)
            isChecked = EyeScrollSettings.isCommandEnabled(this@MainActivity, key)
            thumbTintList = ColorStateList.valueOf(COLOR_TEAL)
            trackTintList = ColorStateList.valueOf(COLOR_SALMON)
            setOnCheckedChangeListener { _, enabled -> EyeScrollSettings.setCommandEnabled(this@MainActivity, key, enabled) }
        }
        row.addView(toggle)
        row.addView(text(description, 12f, COLOR_MUTED).apply { setPadding(0, 5.dp, 0, 0) })
        return row
    }

    private fun updateSetupStatus() {
        if (!::setupStatus.isInitialized) return
        val enabled = isScrollServiceEnabled()
        val connected = ScrollAccessibilityService.isConnected()
        val microphoneReady = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val notificationsAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val accessibilityLabel = when {
            connected -> "Accessibility connected"
            enabled -> "Accessibility enabled · reconnect needed"
            else -> "Accessibility needs setup"
        }
        setupStatus.text = if (connected && microphoneReady) "Ready when you are" else "Finish setup to get started"
        setupDetails.text = "$accessibilityLabel\nMicrophone ${if (microphoneReady) "ready" else "permission needed"}  ·  Notifications ${if (notificationsAllowed) "on" else "off"}"
        val status = VoiceScrollService.currentStatus
        voiceStatus.text = if (status == "Voice scrolling stopped") "Voice service is stopped" else status
    }

    private fun startVoiceScrolling(skipNotificationPermissionPrompt: Boolean = false) {
        if (!isScrollServiceEnabled() || !ScrollAccessibilityService.isConnected()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !skipNotificationPermissionPrompt &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
            return
        }
        startForegroundService(this, Intent(this, VoiceScrollService::class.java))
        updateSetupStatus()
    }

    private fun withAccessibilityDisclosure(onAccepted: () -> Unit) {
        val preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        if (preferences.getBoolean(ACCESSIBILITY_DISCLOSURE_ACCEPTED, false)) {
            onAccepted()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Why EyeScroll needs Accessibility")
            .setMessage(R.string.accessibility_disclosure)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue to settings") { _, _ ->
                preferences.edit().putBoolean(ACCESSIBILITY_DISCLOSURE_ACCEPTED, true).apply()
                onAccepted()
            }
            .show()
    }

    private fun isScrollServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val expected = ComponentName(this, ScrollAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun createNavigationBar() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(7.dp, 7.dp, 7.dp, 7.dp)
        background = roundedBackground(COLOR_INK, 8.dp)
        val home = navItem("⌂   Home", Screen.HOME)
        val console = navItem("▤   Console", Screen.CONSOLE)
        val settings = navItem("⚙   Settings", Screen.SETTINGS)
        addView(home, LinearLayout.LayoutParams(0, -1, 1f))
        addView(console, LinearLayout.LayoutParams(0, -1, 1f))
        addView(settings, LinearLayout.LayoutParams(0, -1, 1f))
    }

    private fun navItem(label: String, screen: Screen) = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        setOnClickListener { showScreen(screen) }
    }

    private fun updateNavigationSelection() {
        if (!::navigationBar.isInitialized || navigationBar.childCount != 3) return
        val screens = listOf(Screen.HOME, Screen.CONSOLE, Screen.SETTINGS)
        screens.forEachIndexed { index, screen ->
            val active = selectedScreen == screen
            (navigationBar.getChildAt(index) as TextView).apply {
                setTextColor(if (active) COLOR_INK else COLOR_CREAM)
                background = if (active) roundedBackground(COLOR_TEAL, 6.dp) else null
            }
        }
    }

    private fun pageContent() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(22.dp, 22.dp, 22.dp, 126.dp)
    }

    private fun actionButton(label: String, primary: Boolean = false, tint: Int? = null, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        minHeight = 54.dp
        setPadding(16.dp, 10.dp, 16.dp, 10.dp)
        setTextColor(if (primary) COLOR_INK else COLOR_INK)
        background = roundedBackground(tint ?: if (primary) COLOR_TEAL else COLOR_SURFACE, 6.dp)
        setOnClickListener { action() }
    }

    private fun card(color: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(18.dp, 18.dp, 18.dp, 18.dp)
        background = roundedBackground(color, 7.dp)
    }

    private fun commandRow(label: String, phrases: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(label, 11f, COLOR_CORAL, bold = true))
        addView(text(phrases, 15f, COLOR_INK, bold = true).apply { setPadding(0, 4.dp, 0, 12.dp) })
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(COLOR_BORDER)
        layoutParams = LinearLayout.LayoutParams(-1, 1.dp).apply { bottomMargin = 12.dp }
    }

    private fun sectionTitle(label: String) = text(label, 20f, COLOR_INK, bold = true)

    private fun text(label: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun editField(hintText: String, input: Int) = EditText(this).apply {
        hint = hintText
        setHintTextColor(COLOR_MUTED)
        setTextColor(COLOR_INK)
        textSize = 15f
        inputType = input
        setSingleLine(true)
        setPadding(14.dp, 12.dp, 14.dp, 12.dp)
        background = roundedBackground(COLOR_CREAM, 4.dp, COLOR_BORDER)
    }

    private fun space(value: Int, horizontal: Boolean = false) = View(this).apply {
        layoutParams = if (horizontal) LinearLayout.LayoutParams(value.dp, 1) else LinearLayout.LayoutParams(1, value.dp)
    }

    private fun roundedBackground(color: Int, radiusDp: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp.dp.toFloat()
        strokeColor?.let { setStroke(1.dp, it) }
    }

    private fun displayAgentName(value: String) = value.split(' ').joinToString(" ") { word ->
        word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) {
            startVoiceScrolling(skipNotificationPermissionPrompt = true)
        } else if (requestCode == REQUEST_MICROPHONE && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startVoiceScrolling(skipNotificationPermissionPrompt = true)
        }
        if (selectedScreen == Screen.HOME) updateSetupStatus()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 10
        private const val REQUEST_NOTIFICATIONS = 11
        private const val PREFERENCES_NAME = "eyescroll_preferences"
        private const val ACCESSIBILITY_DISCLOSURE_ACCEPTED = "accessibility_disclosure_accepted_v2"
        private const val LLM_DATA_DISCLOSURE_ACCEPTED = "llm_data_disclosure_accepted_v2"

        private const val COLOR_CREAM = 0xffffefd2.toInt()
        private const val COLOR_YELLOW = 0xfffff2a5.toInt()
        private const val COLOR_SALMON = 0xfff5a89a.toInt()
        private const val COLOR_TEAL = 0xff6ab0af.toInt()
        private const val COLOR_SURFACE = 0xfffdf8ec.toInt()
        private const val COLOR_INK = 0xff292c2a.toInt()
        private const val COLOR_MUTED = 0xff6f716d.toInt()
        private const val COLOR_CORAL = 0xffbd7268.toInt()
        private const val COLOR_BORDER = 0xffe5d9bc.toInt()
    }
}
