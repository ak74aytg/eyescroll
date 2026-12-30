package com.eyescroll

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import kotlin.math.log10
import kotlin.math.sqrt

/** [SpeechDecoder] backed by Vosk. Pass a grammar to constrain it. */
internal class VoskDecoder(model: Model, grammar: String? = null) : SpeechDecoder {
    private val recognizer =
        if (grammar == null) Recognizer(model, VoiceEngine.SAMPLE_RATE.toFloat())
        else Recognizer(model, VoiceEngine.SAMPLE_RATE.toFloat(), grammar)

    override fun accept(samples: ShortArray, count: Int): Boolean = recognizer.acceptWaveForm(samples, count)
    override fun result(): String = JSONObject(recognizer.result).optString("text")
    override fun partial(): String = JSONObject(recognizer.partialResult).optString("partial")
    override fun reset() = recognizer.reset()
    override fun close() = recognizer.close()
}

/** Owns the microphone for the whole voice session and feeds it to one [UtteranceAssembler]. */
internal class VoiceEngine(
    private val assembler: UtteranceAssembler,
    private val onLevel: (Float) -> Unit,
    /** Reports the microphone in use, on the main thread. */
    private val onRouted: (AudioDeviceInfo?) -> Unit,
    private val onError: (Exception) -> Unit
) {
    @Volatile private var running = false
    /** Set while the assistant speaks, so it never hears itself. */
    @Volatile var muted = false
    private var thread: Thread? = null

    @Volatile private var record: AudioRecord? = null
    /** Records from this device when set. Null leaves the choice to Android. */
    @Volatile var preferredInput: AudioDeviceInfo? = null
        set(value) {
            field = value
            record?.preferredDevice = value
        }

    fun start() {
        running = true
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try {
                var failures = 0
                while (running) {
                    try {
                        record { failures = 0 }
                    } catch (error: IllegalStateException) {
                        // Recording can break when headphones connect or disconnect, so open it again before giving up.
                        if (!running) break
                        if (++failures > MAX_FAILURES) throw error
                        Thread.sleep(REOPEN_DELAY_MS)
                    }
                }
            } catch (error: Exception) {
                if (running) onError(error)
            } finally {
                assembler.close()
            }
        }, "eyescroll-audio").also { it.start() }
    }

    /** Records until stopped, or throws when the microphone fails. */
    // The service starts only after the microphone permission is granted.
    @SuppressLint("MissingPermission")
    private fun record(onAudio: () -> Unit) {
        val chunk = ShortArray(SAMPLE_RATE * UtteranceAssembler.CHUNK_MS / 1000)
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Two seconds of slack so a slow decode never drops audio.
        val opened = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, SAMPLE_RATE * 2 * 2)
        )
        try {
            check(opened.state == AudioRecord.STATE_INITIALIZED) { "The microphone is not available" }
            record = opened
            opened.preferredDevice = preferredInput
            opened.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { onRouted(it.routedDevice) }, Handler(Looper.getMainLooper())
            )
            opened.startRecording()
            while (running) {
                var filled = 0
                while (running && filled < chunk.size) {
                    val read = opened.read(chunk, filled, chunk.size - filled)
                    check(read >= 0) { "Microphone read failed ($read)" }
                    filled += read
                }
                onAudio()
                if (!running || muted) continue
                onLevel(loudness(chunk))
                assembler.feed(chunk, chunk.size)
            }
        } finally {
            record = null
            runCatching { opened.stop() }
            opened.release()
        }
    }

    /** Returns once the native decoders are closed, after which the model may be freed. */
    fun stop() {
        running = false
        thread?.takeIf { it !== Thread.currentThread() }?.join()
        thread = null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val MAX_FAILURES = 5
        private const val REOPEN_DELAY_MS = 400L

        /** Maps roughly -55..-15 dBFS, the range of phone speech, to 0..1. */
        fun loudness(samples: ShortArray): Float {
            var sum = 0.0
            for (sample in samples) sum += sample.toDouble() * sample
            val rms = sqrt(sum / samples.size) / Short.MAX_VALUE
            if (rms <= 0.0) return 0f
            return ((20 * log10(rms) + 55) / 40).toFloat().coerceIn(0f, 1f)
        }
    }
}
