package com.eyescroll

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeadsetMicrophoneTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val shadow = shadowOf(audio)
    private val classic = device(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
    private val music = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
    private var preferred: AudioDeviceInfo? = null
    private val microphone = HeadsetMicrophone(app) { preferred = it }

    private fun device(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()

    private fun connect(vararg outputs: AudioDeviceInfo, inputs: List<AudioDeviceInfo> = emptyList()) {
        shadow.setAvailableCommunicationDevices(outputs.toList())
        shadow.setInputDevices(inputs)
        // Any change makes Android call back.
        shadow.addOutputDevice(music, true)
        idle(0)
    }

    private fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)

    @Test fun `requests headphones that connect later and lets go when they leave`() {
        microphone.start()
        assertNull(audio.communicationDevice)
        connect(classic)
        assertEquals(classic, audio.communicationDevice)
        assertNull(preferred)
        microphone.onRouted(classic)
        shadow.setAvailableCommunicationDevices(emptyList())
        shadow.removeOutputDevice(music, true)
        idle(0)
        assertNull(audio.communicationDevice)
    }

    @Test fun `prefers LE Audio and names its input`() {
        val le = device(AudioDeviceInfo.TYPE_BLE_HEADSET)
        connect(classic, le, inputs = listOf(le))
        microphone.start()
        assertEquals(le, audio.communicationDevice)
        assertEquals(le, preferred)
        microphone.stop()
        assertNull(audio.communicationDevice)
        assertNull(preferred)
    }

    @Test fun `leaves a wired headset alone`() {
        connect(classic, inputs = listOf(device(AudioDeviceInfo.TYPE_WIRED_HEADSET)))
        microphone.start()
        assertNull(audio.communicationDevice)
    }

    @Test fun `asks again after the link drops, then gives music its quality back`() {
        connect(classic)
        microphone.start()
        microphone.onRouted(classic)
        audio.clearCommunicationDevice()
        microphone.onRouted(device(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        idle(6)
        assertEquals(classic, audio.communicationDevice)
        idle(60)
        assertNull(audio.communicationDevice)
    }

    @Test fun `waits for a phone call to end`() {
        connect(classic)
        microphone.start()
        audio.mode = AudioManager.MODE_IN_CALL
        idle(120)
        audio.clearCommunicationDevice()
        audio.mode = AudioManager.MODE_NORMAL
        idle(6)
        assertEquals(classic, audio.communicationDevice)
    }

    @Test @Config(sdk = [30]) fun `uses the older request before Android 12`() {
        shadow.setOutputDevices(listOf(classic))
        microphone.start()
        @Suppress("DEPRECATION") assertTrue(audio.isBluetoothScoOn)
        microphone.stop()
        @Suppress("DEPRECATION") assertFalse(audio.isBluetoothScoOn)
    }
}
