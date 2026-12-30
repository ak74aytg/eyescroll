package com.eyescroll

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Reads short replies aloud. [onSpeaking] lets the caller stop listening meanwhile. */
internal class SpokenReplies(context: Context, private val onSpeaking: (Boolean) -> Unit) {
    private var ready = false
    private val speech: TextToSpeech = TextToSpeech(context.applicationContext) { ready = it == TextToSpeech.SUCCESS }

    init {
        speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = onSpeaking(true)
            override fun onDone(utteranceId: String?) = onSpeaking(false)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = onSpeaking(false)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = onSpeaking(false)
        })
    }

    fun say(text: String) {
        if (!ready) return
        speech.language = Locale.US
        speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    fun stop() { speech.stop() }

    fun close() = speech.shutdown()
}
