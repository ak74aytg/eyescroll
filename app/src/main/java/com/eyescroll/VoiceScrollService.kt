package com.eyescroll

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import java.io.File
import org.json.JSONArray
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Streams microphone audio into local Sherpa-ONNX recognition for the lifetime of voice mode. */
class VoiceScrollService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val setupExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val commandExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val commandSequence = AtomicLong(0)

    @Volatile private var stopping = false
    private var setupInProgress = false
    private var recognizer: OnlineRecognizer? = null
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var recordingThread: Thread? = null
    @Volatile private var isRecording = false
    private var recognizerReleased = false
    private var appsBySpokenName: Map<String, LaunchableAppCatalog.LaunchableApp> = emptyMap()
    private var agentName = "bobby"
    @Volatile private var commandModeEnabled = false
    private var lastRecognizedPhrase = ""
    private var lastRecognizedAt = 0L

    override fun onCreate() {
        super.onCreate()
        agentName = LaunchableAppCatalog.normalize(EyeScrollSettings.agentName(this))
        createNotificationChannel()
        createModeIndicatorChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        stopping = false
        startAsForeground()
        if (!setupInProgress && recognizer == null) {
            setupInProgress = true
            setStatus("Preparing offline voice recognition")
            prepareRecognition()
        }
        return START_NOT_STICKY
    }

    private fun prepareRecognition() {
        setupExecutor.execute {
            var loadedRecognizer: OnlineRecognizer? = null
            try {
                val directory = VoiceModelInstaller.prepare(applicationContext) { percent ->
                    mainHandler.post {
                        if (!stopping && setupInProgress) {
                            setStatus(if (percent >= 0) "Downloading offline voice model · $percent%" else "Downloading offline voice model")
                        }
                    }
                }
                if (stopping) return@execute

                val appCatalog = LaunchableAppCatalog.load(packageManager, packageName)
                val modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(directory, ENCODER_FILE).absolutePath,
                        decoder = File(directory, DECODER_FILE).absolutePath,
                        joiner = File(directory, JOINER_FILE).absolutePath,
                    ),
                    tokens = File(directory, TOKENS_FILE).absolutePath,
                    numThreads = 2,
                    modelType = "zipformer2",
                )
                val config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE_HZ, featureDim = 80),
                    modelConfig = modelConfig,
                    endpointConfig = EndpointConfig(
                        rule1 = EndpointRule(false, 2.4f, 0.0f),
                        rule2 = EndpointRule(true, 1.4f, 0.0f),
                        rule3 = EndpointRule(false, 0.0f, 20.0f),
                    ),
                    enableEndpoint = true,
                )
                val createdRecognizer = OnlineRecognizer(config = config)
                loadedRecognizer = createdRecognizer

                val readyRecognizer = createdRecognizer
                mainHandler.post {
                    if (stopping) {
                        readyRecognizer.release()
                        return@post
                    }
                    recognizer = readyRecognizer
                    recognizerReleased = false
                    appsBySpokenName = appCatalog.appsBySpokenName
                    setupInProgress = false
                    loadedRecognizer = null

                    setStatus("Waiting for “hey $agentName” · ready")
                    startMicrophoneCapture(readyRecognizer)
                }
            } catch (error: Exception) {
                loadedRecognizer?.release()
                mainHandler.post {
                    if (!stopping) fail("Voice recognition could not start", error)
                }
            }
        }
    }

    private fun startMicrophoneCapture(onlineRecognizer: OnlineRecognizer) {
        try {
            val minBufferBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufferBytes <= 0) throw IllegalStateException("Unsupported microphone audio format")
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBufferBytes * 2, SAMPLE_RATE_HZ * 2 / 5),
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                throw IllegalStateException("Android could not initialize microphone capture")
            }
            recorder.startRecording()
            audioRecord = recorder
            isRecording = true
            recordingThread = Thread({ processAudio(recorder, onlineRecognizer) }, "EyeScroll-SherpaAudio").apply {
                isDaemon = true
                start()
            }
            setStatus("Waiting for “hey $agentName” · ready")
        } catch (error: Exception) {
            fail("Could not start microphone capture", error)
        }
    }

    private fun processAudio(recorder: AudioRecord, onlineRecognizer: OnlineRecognizer) {
        val stream = try {
            onlineRecognizer.createStream()
        } catch (error: Exception) {
            if (!stopping && isRecording) mainHandler.post { if (!stopping) fail("Could not start speech decoder", error) }
            return
        }
        val audioBuffer = ShortArray(AUDIO_CHUNK_SAMPLES)
        try {
            while (isRecording && !stopping) {
                val count = recorder.read(audioBuffer, 0, audioBuffer.size)
                if (count < 0) throw IllegalStateException("Microphone read failed with code $count")
                if (count == 0) continue
                val samples = FloatArray(count) { audioBuffer[it] / 32768.0f }
                stream.acceptWaveform(samples, sampleRate = SAMPLE_RATE_HZ)
                while (onlineRecognizer.isReady(stream)) onlineRecognizer.decode(stream)
                if (onlineRecognizer.isEndpoint(stream)) {
                    val phrase = onlineRecognizer.getResult(stream).text
                    onlineRecognizer.reset(stream)
                    if (phrase.isNotBlank()) {
                        Log.i(TAG, "Sherpa transcript: $phrase")
                        mainHandler.post { handleRecognition(phrase) }
                    }
                }
            }
        } catch (error: Exception) {
            if (!stopping && isRecording) {
                Log.e(TAG, "Sherpa streaming microphone recognition failed", error)
                mainHandler.post { if (!stopping) fail("Microphone capture stopped", error) }
            }
        } finally {
            stream.release()
            if (stopping) releaseRecognizer(onlineRecognizer)
        }
    }

    @Synchronized
    private fun releaseRecognizer(onlineRecognizer: OnlineRecognizer) {
        if (recognizerReleased) return
        recognizerReleased = true
        onlineRecognizer.release()
    }

    private fun handleRecognition(phrase: String?) {
        if (stopping || phrase.isNullOrBlank()) return
        val normalizedPhrase = LaunchableAppCatalog.normalize(phrase)
        if (isDuplicateRecognition(normalizedPhrase)) return
        val wakePhrase = "hey $agentName"
        val pausePhrase = "bye $agentName"
        val commandPhrase = when {
            normalizedPhrase == wakePhrase -> {
                commandSequence.incrementAndGet()
                commandModeEnabled = true
                setStatus("${agentDisplayName()} ready · say a command or “$pausePhrase”")
                showModeIndicator("${agentDisplayName()} is listening", "Say a supported command")
                return
            }
            normalizedPhrase == pausePhrase || normalizedPhrase.startsWith("$pausePhrase ") -> {
                commandSequence.incrementAndGet()
                commandModeEnabled = false
                setStatus("${agentDisplayName()} paused · say “$wakePhrase” to resume")
                showModeIndicator("${agentDisplayName()} paused", "Say “$wakePhrase” to resume")
                return
            }
            normalizedPhrase.startsWith("$wakePhrase ") -> {
                if (!commandModeEnabled) {
                    setStatus("${agentDisplayName()} ready · say a command or “$pausePhrase”")
                    showModeIndicator("${agentDisplayName()} is listening", "Say a supported command")
                }
                commandModeEnabled = true
                normalizedPhrase.removePrefix("$wakePhrase ")
            }
            commandModeEnabled -> normalizedPhrase
            else -> return
        }

        if (commandPhrase.isBlank() || commandPhrase == "unk") return
        val sequence = commandSequence.incrementAndGet()
        if (handleSimpleCommand(commandPhrase)) return
        if (EyeScrollSettings.isLlmEnabled(this)) processNaturalLanguageCommand(commandPhrase, sequence)
        else setStatus("Didn't understand · enable the LLM for complex commands")
    }

    private fun showModeIndicator(title: String, message: String) {
        mainHandler.post {
            getSystemService(NotificationManager::class.java).notify(
                MODE_INDICATOR_NOTIFICATION_ID,
                NotificationCompat.Builder(this, MODE_INDICATOR_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .setTimeoutAfter(MODE_INDICATOR_DURATION_MS)
                    .build()
            )
        }
    }

    @Synchronized
    private fun isDuplicateRecognition(phrase: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val isDuplicate = phrase == lastRecognizedPhrase && now - lastRecognizedAt < RECOGNITION_DEDUPE_MS
        lastRecognizedPhrase = phrase
        lastRecognizedAt = now
        return isDuplicate
    }

    /** Keep commands this app already understands completely on-device. */
    private fun handleSimpleCommand(command: String): Boolean {
        val normalized = LaunchableAppCatalog.normalize(command)
        val simpleAction = when (normalized) {
            "down", "next", "scroll down", "go down", "next reel", "next video",
            "go to next reel", "go to next video", "scroll to next reel", "scroll down a bit", "scroll down a little" -> "down"
            "up", "previous", "scroll up", "go up", "previous reel", "previous video",
            "go to previous reel", "go to previous video", "scroll to previous reel", "scroll up a bit", "scroll up a little" -> "up"
            "left", "swipe left" -> "left"
            "right", "swipe right" -> "right"
            "tap", "tap center", "tap the center", "tap the center of the screen", "tap the middle of the screen" -> "tap"
            "play" -> "play_tap"
            "pause" -> "pause_tap"
            "stop" -> "stop_tap"
            "start" -> "start_tap"
            "back" -> "back"
            else -> null
        }
        if (simpleAction != null) {
            val commandKey = when (simpleAction) {
                "down" -> EyeScrollSettings.COMMAND_SCROLL_DOWN
                "up" -> EyeScrollSettings.COMMAND_SCROLL_UP
                "left" -> EyeScrollSettings.COMMAND_SWIPE_LEFT
                "right" -> EyeScrollSettings.COMMAND_SWIPE_RIGHT
                "back" -> EyeScrollSettings.COMMAND_BACK
                "play_tap" -> EyeScrollSettings.COMMAND_PLAY
                "pause_tap" -> EyeScrollSettings.COMMAND_PAUSE
                "stop_tap" -> EyeScrollSettings.COMMAND_STOP
                "start_tap" -> EyeScrollSettings.COMMAND_START
                else -> EyeScrollSettings.COMMAND_TAP
            }
            if (!requireCommandEnabled(commandKey)) return true
            if (!ScrollAccessibilityService.isConnected()) {
                setStatus("Command ignored · accessibility disconnected")
                return true
            }
            when (simpleAction) {
                "down" -> ScrollAccessibilityService.scrollDown()
                "up" -> ScrollAccessibilityService.scrollUp()
                "left" -> ScrollAccessibilityService.swipeLeft()
                "right" -> ScrollAccessibilityService.swipeRight()
                "tap", "play_tap", "pause_tap", "stop_tap", "start_tap" -> ScrollAccessibilityService.tapCenter()
                "back" -> {
                    if (ScrollAccessibilityService.goBack()) setStatus("Went back one step")
                    else setStatus("Back action failed · accessibility disconnected")
                    return true
                }
            }
            setStatus(when (simpleAction) {
                "tap", "play_tap", "pause_tap", "stop_tap", "start_tap" -> "Listening · tapped center"
                "left", "right" -> "Listening · swiped $simpleAction"
                else -> "Listening · scrolled $simpleAction"
            })
            return true
        }

        when (normalized) {
            "mute" -> {
                if (!requireCommandEnabled(EyeScrollSettings.COMMAND_MUTE)) return true
                val audio = getSystemService(AudioManager::class.java)
                audio.setStreamVolume(AudioManager.STREAM_RING, 0, AudioManager.FLAG_SHOW_UI)
                setStatus("Phone ringer muted")
                return true
            }
            "volume up", "volume down" -> {
                val setting = if (normalized == "volume up") EyeScrollSettings.COMMAND_VOLUME_UP else EyeScrollSettings.COMMAND_VOLUME_DOWN
                if (!requireCommandEnabled(setting)) return true
                val direction = if (normalized == "volume up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                getSystemService(AudioManager::class.java)
                    .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
                setStatus(if (direction == AudioManager.ADJUST_RAISE) "Media volume increased" else "Media volume decreased")
                return true
            }
            "close all" -> {
                if (!requireCommandEnabled(EyeScrollSettings.COMMAND_CLOSE_ALL)) return true
                if (ScrollAccessibilityService.goHome()) {
                    setStatus("Went Home · Android keeps background apps running")
                } else {
                    setStatus("Could not return Home · accessibility disconnected")
                }
                return true
            }
        }

        if (normalized.startsWith("close ")) {
            val requestedName = normalized.removePrefix("close ").trim()
            val app = appsBySpokenName[requestedName]
            if (app == null) return false
            if (!requireCommandEnabled(EyeScrollSettings.COMMAND_CLOSE_APP)) return true
            if (!ScrollAccessibilityService.isConnected()) {
                setStatus("Command ignored · accessibility disconnected")
                return true
            }
            if (ScrollAccessibilityService.closeAppWithBack(app.packageName)) {
                setStatus("Sent Back to ${app.displayName} · Android may keep it in Recents")
            } else {
                setStatus("${app.displayName} is not the current app, or Android rejected Back")
            }
            return true
        }

        if (normalized.startsWith("open ")) {
            val requestedName = normalized.removePrefix("open ").trim()
            val app = appsBySpokenName[requestedName]
            if (app == null) return false
            if (!requireCommandEnabled(EyeScrollSettings.COMMAND_OPEN_APP)) return true
            return try {
                startActivity(app.launchIntent())
                setStatus("Requested open · ${app.displayName}")
                true
            } catch (error: RuntimeException) {
                Log.w(TAG, "Android blocked app launch for ${app.displayName}", error)
                setStatus("Android blocked opening ${app.displayName}")
                true
            }
        }
        return false
    }

    private fun requireCommandEnabled(command: String): Boolean {
        if (EyeScrollSettings.isCommandEnabled(this, command)) return true
        setStatus("That command is disabled in EyeScroll settings")
        return false
    }

    private fun agentDisplayName(): String = agentName.split(' ').joinToString(" ") { word ->
        word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private fun processNaturalLanguageCommand(command: String, sequence: Long) {
        setStatus("Planning command with your configured LLM")
        commandExecutor.execute {
            if (commandSequence.get() != sequence || !commandModeEnabled || stopping) return@execute
            val consoleId = AgentConsoleStore.start(command)
            try {
                val config = EyeScrollSettings.llmConfig(this)
                val installedApps = appsBySpokenName.values.map { it.displayName }.distinct()
                val agent = LlmCommandAgent(config) { phase, response ->
                    AgentConsoleStore.addReply(consoleId, phase, response)
                }
                val history = mutableListOf<String>()
                for (stepNumber in 1..MAX_AGENT_STEPS) {
                    if (!agentSessionIsCurrent(sequence)) return@execute
                    val screen = ScrollAccessibilityService.captureScreenTree()
                    val step = agent.nextStep(command, screen.toJson(), history, installedApps)
                    if (!agentSessionIsCurrent(sequence)) return@execute
                    if (step.done) {
                        val summary = step.summary.take(140).ifBlank { "Complex request finished" }
                        AgentConsoleStore.addReply(consoleId, "Agent status", summary)
                        setStatus(summary)
                        return@execute
                    }
                    val action = step.action ?: error("The LLM did not provide the next action.")
                    if (!isAgentActionEnabled(action)) {
                        val reason = "Stopped · enable ${action.type.replace('_', ' ')} in Settings to continue"
                        AgentConsoleStore.addReply(consoleId, "Agent status", reason)
                        setStatus(reason)
                        return@execute
                    }
                    val targetContext = if (action.nodeId.isNotBlank()) screen.contextFor(action.nodeId) else JSONArray()
                    setStatus("Safety review · ${step.summary.take(80)}")
                    val review = agent.review(command, action, targetContext, history)
                    if (!agentSessionIsCurrent(sequence)) return@execute
                    if (!review.safe) {
                        val reason = "Action stopped by safety review · ${review.reason.take(100)}"
                        AgentConsoleStore.addReply(consoleId, "Agent status", reason)
                        setStatus(reason)
                        return@execute
                    }
                    val result = executeAgentAction(action)
                    when (result) {
                        AgentActionResult.BLOCKED -> return@execute
                        AgentActionResult.STALE -> history.add("$stepNumber: target changed; inspect the new screen")
                        AgentActionResult.DONE -> {
                            history.add("$stepNumber: ${step.summary.take(100)} (${action.type})")
                            setStatus("Step $stepNumber · ${step.summary.take(100)}")
                            if (action.type != "wait") Thread.sleep(AFTER_ACTION_DELAY_MS)
                        }
                    }
                }
                if (agentSessionIsCurrent(sequence)) {
                    val reason = "Paused after $MAX_AGENT_STEPS steps to prevent a stuck loop"
                    AgentConsoleStore.addReply(consoleId, "Agent status", reason)
                    setStatus(reason)
                }
            } catch (error: Exception) {
                Log.w(TAG, "Complex command failed", error)
                val reason = "${error.javaClass.simpleName}: ${error.message ?: "LLM request failed"}".take(500)
                AgentConsoleStore.addReply(consoleId, "Agent error", reason)
                if (agentSessionIsCurrent(sequence)) setStatus("Agent paused · check the current screen and LLM connection")
            }
        }
    }

    private fun agentSessionIsCurrent(sequence: Long): Boolean =
        !stopping && commandModeEnabled && commandSequence.get() == sequence && EyeScrollSettings.isLlmEnabled(this)

    private fun isAgentActionEnabled(action: LlmCommandAgent.Action): Boolean {
        val required = when (action.type) {
            "open_app" -> listOf(EyeScrollSettings.COMMAND_OPEN_APP)
            "click_node" -> listOf(EyeScrollSettings.COMMAND_SCREEN_INTERACTION)
            "long_click_node" -> listOf(EyeScrollSettings.COMMAND_SCREEN_INTERACTION, EyeScrollSettings.COMMAND_LONG_PRESS)
            "set_text" -> listOf(EyeScrollSettings.COMMAND_SCREEN_INTERACTION, EyeScrollSettings.COMMAND_TEXT_INPUT)
            "drag_node" -> listOf(EyeScrollSettings.COMMAND_SCREEN_INTERACTION, EyeScrollSettings.COMMAND_DRAG)
            "scroll_node" -> listOf(
                EyeScrollSettings.COMMAND_SCREEN_INTERACTION,
                EyeScrollSettings.COMMAND_SCROLL_CONTAINER,
                when (action.direction) {
                    "up" -> EyeScrollSettings.COMMAND_SCROLL_UP
                    "down" -> EyeScrollSettings.COMMAND_SCROLL_DOWN
                    "left" -> EyeScrollSettings.COMMAND_SWIPE_LEFT
                    else -> EyeScrollSettings.COMMAND_SWIPE_RIGHT
                }
            )
            "swipe" -> listOf(
                if (action.direction == "up") EyeScrollSettings.COMMAND_SCROLL_DOWN
                else if (action.direction == "down") EyeScrollSettings.COMMAND_SCROLL_UP
                else if (action.direction == "left") EyeScrollSettings.COMMAND_SWIPE_LEFT
                else EyeScrollSettings.COMMAND_SWIPE_RIGHT
            )
            "back" -> listOf(EyeScrollSettings.COMMAND_BACK)
            "home" -> listOf(EyeScrollSettings.COMMAND_CLOSE_ALL)
            "open_system_panel" -> listOf(EyeScrollSettings.COMMAND_SYSTEM_NAVIGATION)
            "wait" -> emptyList()
            else -> return false
        }
        return required.all { EyeScrollSettings.isCommandEnabled(this, it) }
    }

    private fun executeAgentAction(action: LlmCommandAgent.Action): AgentActionResult {
        return when (action.type) {
            "open_app" -> {
                val app = appsBySpokenName[LaunchableAppCatalog.normalize(action.value)] ?: return AgentActionResult.BLOCKED
                try {
                    startActivity(app.launchIntent())
                    AgentActionResult.DONE
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Android blocked agent app launch for ${app.displayName}", error)
                    AgentActionResult.BLOCKED
                }
            }
            "click_node", "long_click_node", "set_text", "scroll_node", "drag_node" -> {
                val operation = when (action.type) {
                    "click_node" -> "click"
                    "long_click_node" -> "long_click"
                    "set_text" -> "set_text"
                    "scroll_node" -> "scroll"
                    else -> "drag"
                }
                if (ScrollAccessibilityService.performScreenNodeAction(
                        action.nodeId, action.signature, operation, action.value, action.direction, action.coordinates
                    )) AgentActionResult.DONE else AgentActionResult.STALE
            }
            "swipe" -> if (ScrollAccessibilityService.swipe(action.direction)) AgentActionResult.DONE else AgentActionResult.STALE
            "back" -> if (ScrollAccessibilityService.goBack()) AgentActionResult.DONE else AgentActionResult.STALE
            "home" -> if (ScrollAccessibilityService.goHome()) AgentActionResult.DONE else AgentActionResult.STALE
            "open_system_panel" -> if (ScrollAccessibilityService.openSystemPanel(action.value)) AgentActionResult.DONE else AgentActionResult.STALE
            "wait" -> { Thread.sleep(action.durationMs); AgentActionResult.DONE }
            else -> AgentActionResult.BLOCKED
        }
    }

    private enum class AgentActionResult { DONE, STALE, BLOCKED }

    private fun fail(message: String, error: Exception) {
        Log.e(TAG, message, error)
        setupInProgress = false
        currentStatus = message
        getSystemService(NotificationManager::class.java).notify(
            ERROR_NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Voice control couldn't start")
                .setContentText("$message: ${error.message ?: "unknown error"}")
                .setAutoCancel(true)
                .build()
        )
        stopSelf()
    }

    private fun startAsForeground() {
        val notification = notification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Voice scrolling", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun createModeIndicatorChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    MODE_INDICATOR_CHANNEL_ID,
                    "Voice mode indicators",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Brief pop-up when the assistant starts or pauses listening"
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 70)
                }
            )
        }
    }

    private fun notification(): Notification {
        val stopIntent = Intent(this, VoiceScrollService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this, 42, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("EyeScroll voice control is on")
            .setContentText(currentStatus)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop listening", stopPendingIntent)
            .build()
    }

    private fun setStatus(status: String) {
        currentStatus = status
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        stopping = true
        setupInProgress = false
        commandModeEnabled = false
        currentStatus = "Voice scrolling stopped"
        setupExecutor.shutdownNow()
        commandExecutor.shutdownNow()
        isRecording = false
        val recorder = audioRecord
        audioRecord = null
        try {
            if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Microphone was already stopped", error)
        }
        recorder?.release()
        val audioThread = recordingThread
        audioThread?.interrupt()
        try {
            audioThread?.join(1_500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        recordingThread = null
        if (audioThread?.isAlive != true) {
            recognizer?.let { releaseRecognizer(it) }
        } else {
            Log.w(TAG, "Speech decoder is still shutting down; it will release itself when decoding ends")
        }
        recognizer = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "EyeScrollVoice"
        private const val CHANNEL_ID = "voice_scroll"
        private const val MODE_INDICATOR_CHANNEL_ID = "voice_mode_indicator"
        private const val NOTIFICATION_ID = 20
        private const val ERROR_NOTIFICATION_ID = 21
        private const val MODE_INDICATOR_NOTIFICATION_ID = 22
        private const val MODE_INDICATOR_DURATION_MS = 2_800L
        private const val ACTION_STOP = "com.eyescroll.action.STOP_VOICE_SCROLL"
        private const val SAMPLE_RATE_HZ = 16_000
        private const val AUDIO_CHUNK_SAMPLES = 1_600
        private const val ENCODER_FILE = "encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx"
        private const val DECODER_FILE = "decoder-epoch-99-avg-1-chunk-16-left-128.onnx"
        private const val JOINER_FILE = "joiner-epoch-99-avg-1-chunk-16-left-128.onnx"
        private const val TOKENS_FILE = "tokens.txt"
        private const val AFTER_ACTION_DELAY_MS = 850L
        private const val MAX_AGENT_STEPS = 30
        private const val RECOGNITION_DEDUPE_MS = 1_200L


        @Volatile var currentStatus: String = "Voice scrolling stopped"
            private set
    }
}
