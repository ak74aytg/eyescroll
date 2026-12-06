package com.eyescroll

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.graphics.Color
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {
    private lateinit var setupStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Color.rgb(16, 21, 18))
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28.dp, 36.dp, 28.dp, 24.dp)
        }
        content.addView(TextView(this).apply {
            text = "EyeScroll\n\nVoice scrolling"
            textSize = 30f
            setTextColor(android.graphics.Color.WHITE)
        })
        setupStatus = TextView(this).apply {
            textSize = 15f
            setTextColor(0xff72e0b5.toInt())
            setPadding(0, 12.dp, 0, 16.dp)
        }
        content.addView(setupStatus)
        content.addView(TextView(this).apply {
            text = "Say “down” or “next” to move to the next item. Say “up” or “previous” to go back. “Scroll down/up” and “go down/up” also work. Commands run offline after the first model download (about 40 MB)."
            textSize = 17f
            setTextColor(0xffc3cec7.toInt())
            setPadding(0, 8.dp, 0, 20.dp)
        })
        content.addView(button("Enable or reconnect scrolling service") {
            withAccessibilityDisclosure { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        content.addView(button("Start voice scrolling") {
            withAccessibilityDisclosure { startVoiceScrolling() }
        })
        content.addView(button("Stop voice scrolling") { stopService(Intent(this, VoiceScrollService::class.java)) })
        content.addView(button("Test scroll up") {
            withAccessibilityDisclosure { ScrollAccessibilityService.scrollUp() }
        })
        content.addView(button("Test scroll down") {
            withAccessibilityDisclosure { ScrollAccessibilityService.scrollDown() }
        })
        content.addView(button("Privacy policy") {
            startActivity(Intent(this, PrivacyPolicyActivity::class.java))
        })

        val root = ScrollView(this).apply { addView(content) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    override fun onResume() {
        super.onResume()
        if (::setupStatus.isInitialized) updateSetupStatus()
    }

    private fun updateSetupStatus() {
        val enabled = isScrollServiceEnabled()
        val connected = ScrollAccessibilityService.isConnected()
        val microphoneReady = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val serviceState = when {
            connected -> "connected"
            enabled -> "enabled, reconnect needed"
            else -> "enable required"
        }
        setupStatus.text = "Accessibility: $serviceState   ·   Microphone: ${if (microphoneReady) "ready" else "permission needed"}"
    }

    private fun startVoiceScrolling() {
        if (!isScrollServiceEnabled() || !ScrollAccessibilityService.isConnected()) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val expected = ComponentName(this, ScrollAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MICROPHONE && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (isScrollServiceEnabled() && ScrollAccessibilityService.isConnected()) {
                startForegroundService(this, Intent(this, VoiceScrollService::class.java))
            }
        }
        updateSetupStatus()
    }

    companion object {
        private const val REQUEST_MICROPHONE = 10
        private const val PREFERENCES_NAME = "eyescroll_preferences"
        private const val ACCESSIBILITY_DISCLOSURE_ACCEPTED = "accessibility_disclosure_accepted"
    }
}
