package com.eyescroll

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.vosk.Model
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import com.eyescroll.Assistant.Phase

/**
 * Listens for the lifetime of voice mode, runs direct commands on the device and hands everything else to the
 * optional LLM agent. Fields without a synchronization marker belong to the main thread.
 */
class VoiceScrollService : Service(), Assistant.Controls {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val setupExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    // Not a single thread: a cancelled request may sit in a network call for a while and must not delay the next.
    private val commandExecutor: ExecutorService = Executors.newCachedThreadPool()
    /** Identifies the current agent request. Raising it cancels whatever is running. */
    private val commandSequence = AtomicLong(0)
    private val busySequence = AtomicLong(NOT_BUSY)

    @Volatile private var stopping = false
    private var setupInProgress = false
    private var reloadWanted = false
    private var model: Model? = null
    private var engine: VoiceEngine? = null
    private var assembler: UtteranceAssembler? = null
    @Volatile private var appsBySpokenName: Map<String, LaunchableAppCatalog.LaunchableApp> = emptyMap()
    private lateinit var matcher: CommandMatcher
    private lateinit var replies: SpokenReplies
    private var agentName = "bobby"
    @Volatile private var commandModeEnabled = false
    @Volatile private var dictating = false
    private var commandModeBeforeWake = false
    private var mediaFocus: AudioFocusRequest? = null
    private val followUps = ConcurrentLinkedQueue<String>()
    private val earlierRequests = ArrayDeque<String>()
    private val answers = ArrayBlockingQueue<Boolean>(1)
    private var busyView: Triple<Phase, String, Int>? = null
    private val settle = Runnable { rest() }

    private val isBusy get() = busySequence.get() == commandSequence.get()

    override fun onCreate() {
        super.onCreate()
        agentName = LaunchableAppCatalog.normalize(EyeScrollSettings.agentName(this))
        matcher = CommandMatcher(agentName, emptyList())
        replies = SpokenReplies(this) { speaking -> engine?.muted = speaking }
        createNotificationChannel()
        createModeIndicatorChannel()
        instance = this
        Assistant.controls = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        stopping = false
        startAsForeground()
        if (!setupInProgress && engine == null) prepareRecognition()
        return START_NOT_STICKY
    }

    private fun prepareRecognition() {
        setupInProgress = true
        setStatus("Preparing offline voice recognition")
        show(Phase.PREPARING, message = "Getting ready", floating = false)
        agentName = LaunchableAppCatalog.normalize(EyeScrollSettings.agentName(this))
        val name = agentName
        val voiceModel = EyeScrollSettings.voiceModel(this)
        val llmEnabled = EyeScrollSettings.isLlmEnabled(this)
        val usePhoneRecognizer = llmEnabled &&
            EyeScrollSettings.isOptionEnabled(this, EyeScrollSettings.Option.PHONE_RECOGNIZER) &&
            hasOnDeviceRecognizer(this)

        setupExecutor.execute {
            var loadedModel: Model? = null
            try {
                val directory = VoiceModelInstaller.prepare(applicationContext, voiceModel) { percent ->
                    mainHandler.post {
                        if (!stopping && setupInProgress) {
                            val known = percent.takeIf { it >= 0 }
                            setStatus("Downloading offline voice model" + known?.let { " · $it%" }.orEmpty())
                            Assistant.update { it.copy(message = "Downloading the voice model", progress = known) }
                        }
                    }
                }
                if (stopping) return@execute

                val catalog = LaunchableAppCatalog.load(packageManager, packageName)
                val createdModel = Model(directory.absolutePath)
                loadedModel = createdModel
                val createdMatcher = CommandMatcher(name, catalog.appsBySpokenName.keys)
                val transcriber = if (usePhoneRecognizer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    OnDeviceTranscriber(
                        applicationContext,
                        language = recognizerLanguage(voiceModel),
                        hints = catalog.appsBySpokenName.values.map { it.displayName }.distinct()
                    )
                } else null
                val createdAssembler = UtteranceAssembler(
                    constrained = VoskDecoder(createdModel, catalog.grammar(name, includeDialog = llmEnabled)),
                    newOpenDecoder = { VoskDecoder(createdModel) },
                    newTranscriber = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) transcriber?.open() else null },
                    matcher = createdMatcher,
                    listener = speechListener
                ).apply { dictationAllowed = llmEnabled }
                mainHandler.post {
                    if (stopping) {
                        createdAssembler.close()
                        createdModel.close()
                        return@post
                    }
                    model = createdModel
                    matcher = createdMatcher
                    assembler = createdAssembler
                    appsBySpokenName = catalog.appsBySpokenName
                    setupInProgress = false
                    engine = VoiceEngine(createdAssembler, Assistant::setLevel) { error ->
                        mainHandler.post { if (!stopping) fail("Microphone capture stopped", error) }
                    }.also { it.start() }
                    if (reloadWanted) {
                        reloadWanted = false
                        reload()
                    } else {
                        setStatus("Waiting for “hey $agentName” · ready")
                        rest()
                    }
                }
            } catch (error: Exception) {
                loadedModel?.close()
                mainHandler.post {
                    if (!stopping) fail("Voice recognition could not start", error)
                }
            }
        }
    }

    /** The chosen model's accent, or the phone's own English variant when the choice is plain US English. */
    private fun recognizerLanguage(voiceModel: VoiceModel): String {
        val phone = Locale.getDefault()
        return if (voiceModel.language == "en-US" && phone.language == "en" && phone.country.isNotBlank()) {
            phone.toLanguageTag()
        } else voiceModel.language
    }

    /** Applies settings that are fixed when the recognizer is built. */
    private fun reload() {
        if (stopping) return
        if (setupInProgress) {
            reloadWanted = true
            return
        }
        if (engine == null) return
        commandSequence.incrementAndGet()
        commandModeEnabled = false
        stopListening()
        releaseRecognition()
        prepareRecognition()
    }

    private fun releaseRecognition() {
        engine?.stop()
        engine = null
        assembler = null
        model?.close()
        model = null
        Assistant.setLevel(0f)
    }

    /** The assembler reports from the audio thread. */
    private val speechListener = object : UtteranceAssembler.Listener {
        override fun onConstrained(text: String) = onMain { handleConstrained(LaunchableAppCatalog.normalize(text)) }
        override fun onWake() = onMain {
            commandModeBeforeWake = commandModeEnabled
            wake(alreadyDictating = true)
        }
        override fun onFalseWake() = onMain {
            if (!dictating) return@onMain
            stopListening()
            // An agent request needs command mode, so never switch it off under one.
            if (isBusy) resumeBusyView() else {
                commandModeEnabled = commandModeBeforeWake
                rest()
            }
        }
        override fun onInterim(text: String) = onMain {
            if (dictating) Assistant.update { it.copy(heard = text, heardIsFinal = false) }
        }
        override fun onCommand(command: String) = onMain {
            stopListening()
            Assistant.update { it.copy(heard = command, heardIsFinal = true) }
            if (!runKnownCommand(command)) understandRequest(listOf(command))
        }
        override fun onRequest(transcripts: List<String>) = onMain {
            stopListening()
            understandRequest(transcripts)
        }
        override fun onNothingHeard() = onMain {
            stopListening()
            if (isBusy) resumeBusyView() else rest()
        }
        private fun onMain(block: () -> Unit) { mainHandler.post { if (!stopping) block() } }
    }

    /** Handles speech while no request is being dictated. The recognizer can only answer with known phrases here. */
    private fun handleConstrained(phrase: String) {
        if (dictating) return
        val afterWake = phrase.removePrefix("${matcher.wakePhrase} ").takeIf { it != phrase }
        val command = afterWake ?: phrase
        when {
            phrase == matcher.wakePhrase -> { wake(); return }
            phrase == matcher.pausePhrase || phrase.startsWith("${matcher.pausePhrase} ") -> { sleep(); return }
            command.isBlank() || command == "unk" -> {
                if (afterWake != null) wake()
                return
            }
            // While the agent works, sound from the app it is using must not trigger anything but a stop.
            isBusy && afterWake == null -> { if (command == "stop" || command == "cancel") cancel(); return }
            afterWake != null -> {
                if (!commandModeEnabled && !EyeScrollSettings.isLlmEnabled(this)) announceListening()
                commandModeEnabled = true
            }
            !commandModeEnabled -> return
        }
        if ("unk" in command.split(' ')) {
            if (!EyeScrollSettings.isLlmEnabled(this)) setStatus("Didn't understand · enable the LLM for complex commands")
            return
        }
        Assistant.update { it.copy(heard = command, heardIsFinal = true) }
        runKnownCommand(command)
    }

    /** Runs a phrase from the fixed command list. Returns false when it is not one. */
    private fun runKnownCommand(command: String): Boolean {
        when (command) {
            matcher.pausePhrase -> { sleep(); return true }
            "yes", "no" -> {
                if (Assistant.state.value.phase != Phase.CONFIRMING && !awaitingAnswer) return false
                answer(command == "yes")
                return true
            }
            "cancel" -> { cancel(); return true }
            "stop" -> if (isBusy) { cancel(); return true }
        }
        if (!handleSimpleCommand(command)) return false
        val outcome = currentStatus.removePrefix("Listening · ").replaceFirstChar { it.uppercase() }
        AgentConsoleStore.finish(AgentConsoleStore.start(command), outcome)
        if (!isBusy) finish(Phase.DONE, outcome, COMMAND_RESULT_MS)
        return true
    }

    private fun understandRequest(transcripts: List<String>) {
        val best = transcripts.firstOrNull { it.isNotBlank() } ?: run { if (isBusy) resumeBusyView() else rest(); return }
        Assistant.update { it.copy(heard = best, heardIsFinal = true) }
        for (transcript in transcripts) {
            val command = matcher.resolve(transcript) ?: continue
            // Approval must be the best reading, not one of the guesses behind it.
            if (command == "yes" && transcript != best) continue
            if (runKnownCommand(command)) return
        }
        when {
            !EyeScrollSettings.isLlmEnabled(this) -> {
                setStatus("Didn't understand · enable the LLM for complex commands")
                finish(Phase.PROBLEM, "I only know direct commands until AI mode is on", PROBLEM_MS)
            }
            isBusy -> {
                followUps.add(best)
                if (awaitingAnswer) resumeBusyView() else show(Phase.WORKING, message = "Got it, adjusting")
            }
            else -> startRequest(best, transcripts.filter { it != best })
        }
    }

    private fun wake(alreadyDictating: Boolean = false) {
        commandModeEnabled = true
        if (!EyeScrollSettings.isLlmEnabled(this)) {
            announceListening()
            rest()
            return
        }
        setStatus("${agentDisplayName()} is listening · say your request")
        replies.stop()
        dictating = true
        if (!alreadyDictating) assembler?.startDictation()
        if (EyeScrollSettings.isOptionEnabled(this, EyeScrollSettings.Option.QUIET_MEDIA)) quietMedia()
        Assistant.update { it.copy(heard = "", heardIsFinal = false) }
        show(Phase.LISTENING, message = if (isBusy) "Still working. Add something?" else "I'm listening")
        if (!EyeScrollSettings.isOptionEnabled(this, EyeScrollSettings.Option.FLOATING_BOX)) {
            showModeIndicator("${agentDisplayName()} is listening", "Say your request")
        }
    }

    private fun announceListening() {
        setStatus("${agentDisplayName()} ready · say a command or “${matcher.pausePhrase}”")
        showModeIndicator("${agentDisplayName()} is listening", "Say a supported command")
    }

    private fun sleep() {
        commandSequence.incrementAndGet()
        answers.offer(false)
        stopListening()
        commandModeEnabled = false
        setStatus("${agentDisplayName()} paused · say “${matcher.wakePhrase}” to resume")
        showModeIndicator("${agentDisplayName()} paused", "Say “${matcher.wakePhrase}” to resume")
        rest()
    }

    private fun stopListening() {
        dictating = false
        assembler?.stopDictation()
        mediaFocus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        mediaFocus = null
    }

    private fun quietMedia() {
        if (mediaFocus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            ).build()
        getSystemService(AudioManager::class.java).requestAudioFocus(request)
        mediaFocus = request
    }

    // Assistant.Controls

    override fun listen() {
        if (engine != null) wake()
    }

    override fun submit(text: String) {
        if (text.isBlank() || engine == null) return
        stopListening()
        commandModeEnabled = true
        understandRequest(listOf(text.trim()))
    }

    override fun beginEditing() {
        mainHandler.removeCallbacks(settle)
        stopListening()
    }

    override fun cancel() {
        val wasBusy = isBusy
        commandSequence.incrementAndGet()
        answers.offer(false)
        followUps.clear()
        stopListening()
        if (wasBusy) {
            setStatus("Stopped")
            finish(Phase.DONE, "Stopped", COMMAND_RESULT_MS)
        } else rest()
    }

    override fun answer(allow: Boolean) {
        if (!awaitingAnswer) return
        stopListening()
        answers.offer(allow)
        show(Phase.WORKING, message = if (allow) "Continuing" else "Leaving it")
    }

    // What the user sees

    private fun show(phase: Phase, message: String, step: Int = 0, floating: Boolean = EyeScrollSettings.isLlmEnabled(this)) {
        mainHandler.removeCallbacks(settle)
        if (phase == Phase.THINKING || phase == Phase.WORKING || phase == Phase.CONFIRMING) busyView = Triple(phase, message, step)
        val box = floating && EyeScrollSettings.isOptionEnabled(this, EyeScrollSettings.Option.FLOATING_BOX)
        Assistant.update { it.copy(phase = phase, message = message, progress = null, step = step, floating = box) }
    }

    /** Returns to the agent's progress or question after listening for an addition. */
    private fun resumeBusyView() {
        val (phase, message, step) = busyView ?: return
        show(phase, message, step)
    }

    /** Shows a result, then goes quiet. */
    private fun finish(phase: Phase, message: String, visibleMs: Long) {
        show(phase, message)
        mainHandler.postDelayed(settle, visibleMs)
    }

    private fun rest() {
        mainHandler.removeCallbacks(settle)
        if (stopping || engine == null) return
        val phase = if (commandModeEnabled) Phase.READY else Phase.SLEEPING
        Assistant.update { it.copy(phase = phase, message = "", step = 0, floating = false) }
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
            "back", "go back" -> "back"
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
            "close all", "go home" -> {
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

    @Volatile private var awaitingAnswer = false

    private fun startRequest(command: String, otherTranscripts: List<String>) {
        val sequence = commandSequence.incrementAndGet()
        busySequence.set(sequence)
        followUps.clear()
        answers.clear()
        val earlier = earlierRequests.toList()
        setStatus("Planning command with your configured LLM")
        show(Phase.THINKING, "Thinking")
        commandExecutor.execute {
            val consoleId = AgentConsoleStore.start(command)
            val outcome = try {
                runAgent(command, otherTranscripts, earlier, sequence, consoleId)
            } catch (error: InterruptedException) {
                null
            } catch (error: Exception) {
                Log.w(TAG, "Complex command failed", error)
                AgentConsoleStore.addReply(
                    consoleId, "Agent error",
                    "${error.javaClass.simpleName}: ${error.message ?: "LLM request failed"}".take(500)
                )
                Outcome(false, "Something went wrong. Check the Activity tab.")
            }
            AgentConsoleStore.finish(consoleId, outcome?.message ?: "Stopped")
            mainHandler.post {
                if (outcome == null || stopping || commandSequence.get() != sequence) return@post
                busySequence.compareAndSet(sequence, NOT_BUSY)
                setStatus(outcome.message)
                earlierRequests.addLast("$command → ${outcome.message}")
                while (earlierRequests.size > MAX_EARLIER_REQUESTS) earlierRequests.removeFirst()
                // Something said in the last moment still counts, as a new request.
                val late = followUps.poll()
                when {
                    dictating -> Unit
                    late != null -> startRequest(late, emptyList())
                    else -> {
                        finish(if (outcome.success) Phase.DONE else Phase.PROBLEM, outcome.message, PROBLEM_MS)
                        if (EyeScrollSettings.isOptionEnabled(this, EyeScrollSettings.Option.SPOKEN_REPLIES)) replies.say(outcome.message)
                    }
                }
            }
        }
    }

    private class Outcome(val success: Boolean, val message: String)

    /** Works through one request step by step. Returns null when it was cancelled. */
    private fun runAgent(
        command: String,
        otherTranscripts: List<String>,
        earlier: List<String>,
        sequence: Long,
        consoleId: Long
    ): Outcome? {
        val installedApps = appsBySpokenName.values.map { it.displayName }.distinct()
        val agent = LlmCommandAgent(EyeScrollSettings.llmConfig(this)) { phase, response ->
            AgentConsoleStore.addReply(consoleId, phase, response)
        }
        val history = mutableListOf<String>()
        val additions = mutableListOf<String>()
        for (stepNumber in 1..MAX_AGENT_STEPS) {
            if (!agentSessionIsCurrent(sequence)) return null
            while (true) additions.add(followUps.poll() ?: break)
            val context = LlmCommandAgent.RequestContext(otherTranscripts, additions.toList(), earlier)
            val screen = ScrollAccessibilityService.captureScreenTree()
            val step = agent.nextStep(command, context, screen.toJson(), history, installedApps)
            if (!agentSessionIsCurrent(sequence)) return null
            if (step.done) {
                if (followUps.isNotEmpty()) continue
                return Outcome(true, step.summary.take(140).ifBlank { "Done" })
            }
            val action = step.action ?: error("The LLM did not provide the next action.")
            if (!isAgentActionEnabled(action)) {
                return Outcome(false, "Turn on “${action.type.replace('_', ' ')}” in Settings to continue")
            }
            val targetContext = if (action.nodeId.isNotBlank()) screen.contextFor(action.nodeId) else JSONArray()
            progress(sequence, stepNumber, step.summary)
            val review = agent.review(command, context, action, targetContext, history)
            if (!agentSessionIsCurrent(sequence)) return null
            if (!review.safe) {
                AgentConsoleStore.addReply(consoleId, "Asked you", "${step.summary}\n${review.reason}")
                val allowed = askUser(sequence, stepNumber, step.summary, review.reason)
                if (!agentSessionIsCurrent(sequence)) return null
                AgentConsoleStore.addReply(consoleId, "Your answer", if (allowed) "Allowed" else "Not allowed")
                if (!allowed) return Outcome(false, "Stopped before: ${step.summary.take(100)}")
            }
            when (executeAgentAction(action)) {
                AgentActionResult.BLOCKED -> return Outcome(false, "Android blocked: ${step.summary.take(100)}")
                AgentActionResult.STALE -> history.add("$stepNumber: target changed; inspect the new screen")
                AgentActionResult.DONE -> {
                    history.add("$stepNumber: ${step.summary.take(100)} (${action.type})")
                    if (action.type != "wait") Thread.sleep(AFTER_ACTION_DELAY_MS)
                }
            }
        }
        return Outcome(false, "Paused after $MAX_AGENT_STEPS steps to avoid a loop")
    }

    private fun progress(sequence: Long, step: Int, summary: String) = mainHandler.post {
        if (!agentSessionIsCurrent(sequence)) return@post
        setStatus("Step $step · ${summary.take(100)}")
        // Keep the live transcript on screen while the user is adding something.
        if (!dictating) show(Phase.WORKING, summary.take(140), step)
    }

    /** The reviewer was not sure this is what the user asked for, so only the user can approve it. */
    private fun askUser(sequence: Long, step: Int, summary: String, reason: String): Boolean {
        answers.clear()
        awaitingAnswer = true
        mainHandler.post {
            if (!agentSessionIsCurrent(sequence)) return@post
            stopListening()
            setStatus("Needs your OK · ${summary.take(80)}")
            show(Phase.CONFIRMING, "${summary.take(100)}\n${reason.take(120)}", step)
        }
        return try {
            answers.poll(ANSWER_TIMEOUT_S, TimeUnit.SECONDS) ?: false
        } finally {
            awaitingAnswer = false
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
        getSystemService(NotificationManager::class.java).notify(
            ERROR_NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Voice control couldn't start")
                .setContentText("$message: ${error.message ?: "unknown error"}")
                .setAutoCancel(true)
                .build()
        )
        failure = "$message. ${error.message.orEmpty()}".trim()
        stopSelf()
    }

    private var failure: String? = null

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

    private fun setStatus(status: String) {
        currentStatus = status
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        stopping = true
        setupInProgress = false
        commandModeEnabled = false
        commandSequence.incrementAndGet()
        mainHandler.removeCallbacks(settle)
        stopListening()
        setupExecutor.shutdownNow()
        commandExecutor.shutdownNow()
        releaseRecognition()
        replies.close()
        if (Assistant.controls === this) Assistant.controls = null
        if (instance === this) instance = null
        Assistant.update { Assistant.State(message = failure.orEmpty()) }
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
        private const val AFTER_ACTION_DELAY_MS = 850L
        private const val MAX_AGENT_STEPS = 30
        private const val MAX_EARLIER_REQUESTS = 3
        private const val NOT_BUSY = -1L
        private const val COMMAND_RESULT_MS = 1_800L
        private const val PROBLEM_MS = 5_000L
        private const val ANSWER_TIMEOUT_S = 45L

        private var instance: VoiceScrollService? = null

        fun start(context: Context) = context.startForegroundService(Intent(context, VoiceScrollService::class.java))
        fun stop(context: Context) = context.stopService(Intent(context, VoiceScrollService::class.java))

        /** Call from the main thread after changing the name, voice model, or LLM mode. Does nothing when stopped. */
        fun applySettings() { instance?.reload() }
    }

    private var currentStatus = "Starting"
}
