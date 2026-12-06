package com.eyescroll

import android.graphics.Color
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** In-app access to the app's privacy policy. */
class PrivacyPolicyActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Color.rgb(16, 21, 18))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = ScrollView(this).apply {
            addView(TextView(this@PrivacyPolicyActivity).apply {
                text = getString(R.string.privacy_policy_content)
                textSize = 16f
                setTextColor(0xffe1e9e4.toInt())
                setPadding(24.dp, 28.dp, 24.dp, 32.dp)
                setTextIsSelectable(true)
            })
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()
}
