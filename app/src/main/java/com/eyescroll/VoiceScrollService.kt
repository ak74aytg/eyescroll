package com.eyescroll

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Streams microphone audio into local Vosk recognition for the lifetime of voice mode. */
class VoiceScrollService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val setupExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile private var stopping = false
    private var setupInProgress = false
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speechService: SpeechService? = null
    private var appsBySpokenName: Map<String, LaunchableAppCatalog.LaunchableApp> = emptyMap()
    private var lastUnrecognizedFeedbackAt = 0L
    private var commandModeEnabled = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        stopping = false
        startAsForeground()
        if (!setupInProgress && speechService == null) {
            setupInProgress = true
            setStatus("Preparing offline voice recognition")
            prepareRecognition()
        }
        return START_NOT_STICKY
    }

    private fun prepareRecognition() {
        setupExecutor.execute {
            var loadedModel: Model? = null
            var loadedRecognizer: Recognizer? = null
            var loadedSpeechService: SpeechService? = null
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
                val createdModel = Model(directory.absolutePath)
                loadedModel = createdModel
                val createdRecognizer = Recognizer(createdModel, SAMPLE_RATE_HZ, appCatalog.grammar())
                createdRecognizer.setWords(true)
                loadedRecognizer = createdRecognizer
                val createdSpeechService = SpeechService(createdRecognizer, SAMPLE_RATE_HZ)
                loadedSpeechService = createdSpeechService

                val readyModel = createdModel
                val readyRecognizer = createdRecognizer
                val readySpeechService = createdSpeechService
                mainHandler.post {
                    if (stopping) {
                        readySpeechService.shutdown()
                        readyRecognizer.close()
                        readyModel.close()
                        return@post
                    }
                    model = readyModel
                    recognizer = readyRecognizer
                    speechService = readySpeechService
                    appsBySpokenName = appCatalog.appsBySpokenName
                    setupInProgress = false
                    loadedSpeechService = null
                    loadedRecognizer = null
                    loadedModel = null

                    setStatus("Waiting for “hey bobby” · offline")
                    if (!readySpeechService.startListening(recognitionListener)) {
                        fail("Could not start microphone capture", IllegalStateException("Vosk audio stream was already active"))
                    }
                }
            } catch (error: Exception) {
                loadedSpeechService?.shutdown()
                loadedRecognizer?.close()
                loadedModel?.close()
                mainHandler.post {
                    if (!stopping) fail("Voice recognition could not start", error)
                }
            }
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) = Unit

        override fun onResult(hypothesis: String?) {
            handleRecognition(hypothesis)
        }

        override fun onFinalResult(hypothesis: String?) {
            handleRecognition(hypothesis)
        }

        override fun onError(exception: Exception?) {
            Log.e(TAG, "Continuous microphone recognition failed", exception)
            if (!stopping) fail("Microphone capture stopped", exception ?: IllegalStateException("Unknown audio error"))
        }

        override fun onTimeout() = Unit
    }

    private fun handleRecognition(json: String?) {
        if (stopping || json.isNullOrBlank()) return
        val result = try {
            JSONObject(json)
        } catch (error: Exception) {
            Log.w(TAG, "Ignoring malformed Vosk result", error)
            return
        }
        val phrase = result.optString("text")
        val normalizedPhrase = LaunchableAppCatalog.normalize(phrase)
        val wakePhrase = "$WAKE_PHRASE "
        val stopPhrase = "$STOP_PHRASE "
        val commandPhrase = when {
            normalizedPhrase == WAKE_PHRASE -> {
                commandModeEnabled = true
                setStatus("Bobby ready · say a command or “bye bobby”")
                return
            }
            normalizedPhrase == STOP_PHRASE || normalizedPhrase.startsWith(stopPhrase) -> {
                commandModeEnabled = false
                setStatus("Bobby paused · say “hey bobby” to resume")
                return
            }
            normalizedPhrase.startsWith(wakePhrase) -> {
                commandModeEnabled = true
                normalizedPhrase.removePrefix(wakePhrase)
            }
            commandModeEnabled -> normalizedPhrase
            else -> return
        }

        if (tryOpenApp(commandPhrase)) return
        val command = commandFrom(commandPhrase)
        if (command == null) {
            val now = SystemClock.elapsedRealtime()
            if (commandPhrase.isNotBlank() && !commandPhrase.equals("[unk]", ignoreCase = true) && now - lastUnrecognizedFeedbackAt > 3_000L) {
                lastUnrecognizedFeedbackAt = now
                setStatus("Heard “${commandPhrase.take(36)}” · try “tap”, “next” or “previous”")
            }
            return
        }
        if (!ScrollAccessibilityService.isConnected()) {
            setStatus("Heard “$command” · accessibility disconnected")
            return
        }
        when (command) {
            "up" -> ScrollAccessibilityService.scrollUp()
            "down" -> ScrollAccessibilityService.scrollDown()
            "tap" -> ScrollAccessibilityService.tapCenter()
        }
        Log.i(TAG, "Recognized voice command: $command")
        if (command == "tap") {
            val confidence = commandConfidence(result, command)
            val confidenceText = confidence?.let { " · ${it}%" }.orEmpty()
            setStatus("Listening continuously · tapped center$confidenceText")
            return
        }
        val direction = if (command == "down") "next" else "previous"
        val confidence = commandConfidence(result, command)
        val confidenceText = confidence?.let { " · ${it}%" }.orEmpty()
        setStatus("Listening continuously · heard “$direction”$confidenceText")
    }

    private fun tryOpenApp(phrase: String): Boolean {
        val normalized = LaunchableAppCatalog.normalize(phrase)
        if (!normalized.startsWith("open ")) return false

        val spokenName = normalized.removePrefix("open ").trim()
        val app = appsBySpokenName[spokenName]
        if (app == null) {
            setStatus("No installed app matches “${spokenName.take(30)}”")
            return true
        }

        return try {
            startActivity(app.launchIntent())
            Log.i(TAG, "Recognized app launch command: ${app.displayName} (${app.packageName})")
            setStatus("Requested open · ${app.displayName}")
            true
        } catch (error: RuntimeException) {
            // Android can block activity launches while the voice service is in the background.
            Log.w(TAG, "Android blocked app launch for ${app.displayName}", error)
            setStatus("Android blocked opening ${app.displayName}")
            true
        }
    }

    private fun commandFrom(phrase: String): String? {
        val words = phrase.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+"))
        return commandForWord(words.lastOrNull { it in COMMAND_WORDS })
    }

    private fun commandForWord(word: String?): String? = when (word) {
            "down", "next" -> "down"
            "up", "previous" -> "up"
            "tap" -> "tap"
            else -> null
    }

    private fun commandConfidence(result: JSONObject, command: String): Int? {
        val recognizedWords = result.optJSONArray("result") ?: return null
        for (index in recognizedWords.length() - 1 downTo 0) {
            val item = recognizedWords.optJSONObject(index) ?: continue
            val word = item.optString("word")
            if (commandForWord(word) == command) {
                val confidence = item.optDouble("conf", Double.NaN)
                if (confidence.isFinite()) return (confidence * 100).toInt().coerceIn(0, 100)
            }
        }
        return null
    }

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
        currentStatus = "Voice scrolling stopped"
        setupExecutor.shutdownNow()
        speechService?.stop()
        speechService?.shutdown()
        speechService = null
        recognizer?.close()
        recognizer = null
        model?.close()
        model = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "EyeScrollVoice"
        private const val CHANNEL_ID = "voice_scroll"
        private const val NOTIFICATION_ID = 20
        private const val ERROR_NOTIFICATION_ID = 21
        private const val ACTION_STOP = "com.eyescroll.action.STOP_VOICE_SCROLL"
        private const val SAMPLE_RATE_HZ = 16_000f
        private const val WAKE_PHRASE = "hey bobby"
        private const val STOP_PHRASE = "bye bobby"
        private val COMMAND_WORDS = setOf("up", "down", "next", "previous", "tap")

        @Volatile var currentStatus: String = "Voice scrolling stopped"
            private set
    }
}
