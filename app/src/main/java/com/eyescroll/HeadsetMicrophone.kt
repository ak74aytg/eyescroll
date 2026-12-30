package com.eyescroll

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Asks Android for the microphone of connected Bluetooth headphones.
 *
 * Headphones play music over a link that has no microphone, so Android records from the phone until an app requests the
 * link used for calls. Android keeps the phone's microphone in use until that link is up. Main thread only.
 */
internal class HeadsetMicrophone(context: Context, private val onPreferredInput: (AudioDeviceInfo?) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var requested: Int? = null
    private var inUse = false
    private var retries = 0
    private val checkLink = Runnable { retry() }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = update()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = update()
    }

    fun start() {
        if (started) return
        started = true
        // Reports the devices that are already connected, too.
        audio.registerAudioDeviceCallback(devices, handler)
        update()
    }

    fun stop() {
        if (!started) return
        started = false
        audio.unregisterAudioDeviceCallback(devices)
        release()
    }

    /** Call when recording moves to another microphone. */
    fun onRouted(device: AudioDeviceInfo?) {
        inUse = device != null && isBluetooth(device)
        if (inUse) {
            retries = 0
            handler.removeCallbacks(checkLink)
        } else if (requested != null) {
            handler.removeCallbacks(checkLink)
            handler.postDelayed(checkLink, LINK_WAIT_MS)
        }
    }

    private fun update() {
        if (!started) return
        val headset = findHeadset()
        if (headset?.id == requested) return
        release()
        if (headset == null) return
        requested = headset.id
        request(headset)
        handler.postDelayed(checkLink, LINK_WAIT_MS)
    }

    private fun findHeadset(): AudioDeviceInfo? {
        // A plugged-in headset has its own microphone, and Android already uses it.
        if (audio.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type in WIRED }) return null
        val candidates =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.availableCommunicationDevices
            else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        return candidates.firstOrNull { it.type == TYPE_BLE_HEADSET } ?: candidates.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun request(headset: AudioDeviceInfo) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (!audio.setCommunicationDevice(headset)) Log.w(TAG, "Android refused the headset microphone")
            } else {
                @Suppress("DEPRECATION") audio.startBluetoothSco()
                @Suppress("DEPRECATION") audio.isBluetoothScoOn = true
            }
            // Android moves recording to a classic headset by itself, once the link is up. An LE Audio one must be named.
            if (headset.type == TYPE_BLE_HEADSET) {
                onPreferredInput(audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == TYPE_BLE_HEADSET })
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not use the headset microphone", error)
        }
    }

    /** The headset can refuse or drop the link, for example while it is busy with another phone. */
    private fun retry() {
        if (!started || inUse || requested == null) return
        val inCall = audio.mode != AudioManager.MODE_NORMAL
        if (!inCall && ++retries > MAX_RETRIES) {
            Log.w(TAG, "The headset did not open its microphone; staying with the phone's")
            return release(keepRequested = true)
        }
        // A phone call owns the link. Wait for it to end.
        if (!inCall) findHeadset()?.let(::request)
        handler.postDelayed(checkLink, LINK_WAIT_MS)
    }

    /** With [keepRequested], the same headset is not asked again until it reconnects. */
    private fun release(keepRequested: Boolean = false) {
        handler.removeCallbacks(checkLink)
        if (requested != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audio.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION") audio.isBluetoothScoOn = false
                @Suppress("DEPRECATION") audio.stopBluetoothSco()
            }
            onPreferredInput(null)
        }
        if (!keepRequested) {
            requested = null
            retries = 0
        }
    }

    companion object {
        private const val TAG = "EyeScrollHeadset"
        private const val LINK_WAIT_MS = 5_000L
        private const val MAX_RETRIES = 3
        /** [AudioDeviceInfo.TYPE_BLE_HEADSET], which older Android versions never report. */
        private const val TYPE_BLE_HEADSET = 26
        private val WIRED = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)

        fun isBluetooth(device: AudioDeviceInfo) =
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || device.type == TYPE_BLE_HEADSET
    }
}
