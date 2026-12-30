package com.eyescroll

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue

/**
 * Transcribes requests with the phone's own offline speech recognizer, which is far more accurate than the small Vosk
 * model for free speech. It reads our microphone stream through a pipe, so the microphone stays open without
 * flickering, and only the on-device recognizer is ever used: audio does not leave the phone.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class OnDeviceTranscriber(
    private val context: Context,
    private val language: String,
    private val hints: List<String>
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var failures = 0
    @Volatile private var modelRequested = false

    /** Null once the recognizer has proven unusable on this phone; Vosk then carries on alone. */
    fun open(): RequestTranscriber? = if (failures >= MAX_FAILURES) null else Session()

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints.take(MAX_HINTS)))

    private inner class Session : RequestTranscriber, RecognitionListener {
        @Volatile override var partial = ""
            private set
        private val readEnd: ParcelFileDescriptor
        private val audio = LinkedBlockingQueue<ByteArray>()
        private var recognizer: SpeechRecognizer? = null
        private var results: List<String>? = null
        private var callback: ((List<String>) -> Unit)? = null
        private var closed = false
        private val timeout = Runnable { complete(listOf(partial)) }

        init {
            val (read, write) = ParcelFileDescriptor.createPipe()
            readEnd = read
            Thread({
                // Closing the pipe tells the recognizer that the request is over.
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(write).use { output ->
                        while (true) {
                            val bytes = audio.take()
                            if (bytes.isEmpty()) break
                            output.write(bytes)
                        }
                    }
                }
            }, "eyescroll-transcriber").start()
            main.post(::begin)
        }

        private fun begin() {
            if (closed) return
            try {
                recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also {
                    it.setRecognitionListener(this)
                    it.startListening(
                        intent()
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceEngine.SAMPLE_RATE)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    )
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "On-device recognizer could not start", error)
                failures = MAX_FAILURES
                complete(emptyList())
            }
        }

        override fun write(samples: ShortArray, count: Int) {
            val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (index in 0 until count) bytes.putShort(samples[index])
            audio.offer(bytes.array())
        }

        override fun finish(onResult: (List<String>) -> Unit) {
            audio.offer(END)
            main.post {
                val ready = results
                if (ready != null || closed) onResult(ready.orEmpty())
                else {
                    callback = onResult
                    main.postDelayed(timeout, FINISH_TIMEOUT_MS)
                }
            }
        }

        override fun cancel() {
            audio.offer(END)
            main.post(::release)
        }

        private fun complete(transcripts: List<String>) {
            if (closed) return
            val usable = transcripts.filter { it.isNotBlank() }
            results = usable
            release()
            callback?.invoke(usable)
            callback = null
        }

        private fun release() {
            if (closed) return
            closed = true
            main.removeCallbacks(timeout)
            audio.offer(END)
            recognizer?.destroy()
            recognizer = null
            runCatching { readEnd.close() }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                ?.takeIf { it.isNotBlank() }?.let { partial = it }
        }

        override fun onResults(finalResults: Bundle?) {
            failures = 0
            complete(finalResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
        }

        override fun onError(error: Int) {
            if (closed) return
            Log.w(TAG, "On-device recognizer error $error")
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Unit
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    // Supported but not installed yet. Ask once; later requests use it when it is ready.
                    if (modelRequested) failures++
                    else {
                        modelRequested = true
                        runCatching { recognizer?.triggerModelDownload(intent()) }
                    }
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> failures = MAX_FAILURES
                else -> failures++
            }
            complete(listOf(partial))
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        private const val TAG = "EyeScrollTranscriber"
        private const val MAX_FAILURES = 3
        private const val MAX_HINTS = 150
        private const val FINISH_TIMEOUT_MS = 1_800L
        private val END = ByteArray(0)
    }
}

/** Kept outside [OnDeviceTranscriber] so that older Android versions never load that class. */
internal fun hasOnDeviceRecognizer(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
