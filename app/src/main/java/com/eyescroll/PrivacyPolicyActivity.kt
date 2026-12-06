package com.eyescroll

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
        window.decorView.setBackgroundColor(0xffffefd2.toInt())
        window.statusBarColor = 0xffffefd2.toInt()
        window.navigationBarColor = 0xffffefd2.toInt()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = true
        val root = ScrollView(this).apply {
            addView(TextView(this@PrivacyPolicyActivity).apply {
                text = getString(R.string.privacy_policy_content)
                textSize = 16f
                setTextColor(0xff292c2a.toInt())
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
