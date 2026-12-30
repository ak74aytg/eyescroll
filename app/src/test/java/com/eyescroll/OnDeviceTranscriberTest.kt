package com.eyescroll

import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnDeviceTranscriberTest {
    private val transcriber = OnDeviceTranscriber(RuntimeEnvironment.getApplication(), "en-IN", listOf("Instagram"))
    private val main = shadowOf(Looper.getMainLooper())
    private val recognizer get() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun texts(vararg text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*text)) }
    private fun start() = transcriber.open()!!.also { main.idle() }

    @Test fun `keeps the live text when the final result is empty`() {
        val session = start()
        recognizer.triggerOnPartialResults(texts("send this real to pranjay"))
        recognizer.triggerOnResults(texts(""))
        main.idle()
        assertTrue(session.ended)
        var result: List<String>? = null
        session.finish { result = it }
        main.idle()
        assertEquals(listOf("send this real to pranjay"), result)
        assertTrue(session.log.any { "final:" in it })
    }

    @Test fun `a final result that lost words does not replace the live text`() {
        val session = start()
        recognizer.triggerOnPartialResults(texts("send this real to pranjay"))
        recognizer.triggerOnResults(texts("send this"))
        main.idle()
        assertEquals("send this real to pranjay", session.partial)
    }

    @Test fun `uses the live text when the final result is late`() {
        val session = start()
        recognizer.triggerOnPartialResults(texts("like this reel"))
        var result: List<String>? = null
        session.finish { result = it }
        main.idle()
        assertNull(result)
        main.idleFor(Duration.ofMillis(1_300))
        assertEquals(listOf("like this reel"), result)
    }

    @Test fun `rests after repeated errors and then tries again`() {
        repeat(3) {
            start()
            recognizer.triggerOnError(SpeechRecognizer.ERROR_CLIENT)
            main.idle()
        }
        assertNull(transcriber.open())
        main.idleFor(Duration.ofSeconds(61))
        assertNotNull(transcriber.open())
    }
}
