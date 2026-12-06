package com.eyescroll

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Sends vertical scroll and tap gestures to whichever app is currently in the foreground. */
class ScrollAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        Log.v(TAG, "Accessibility event received: type=${event?.eventType}")
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted by system")
    }

    companion object {
        @Volatile private var instance: ScrollAccessibilityService? = null
        @Volatile private var lastGestureAt = 0L
        private const val TAG = "EyeScrollA11y"

        fun isConnected(): Boolean = instance != null

        fun scrollUp() = scroll(towardTop = true)
        fun scrollDown() = scroll(towardTop = false)
        fun tapCenter() {
            val service = instance ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - lastGestureAt < GESTURE_COOLDOWN_MS) return
            lastGestureAt = now

            val metrics = service.resources.displayMetrics
            val centerX = metrics.widthPixels / 2f
            val centerY = metrics.heightPixels / 2f
            val path = Path().apply {
                moveTo(centerX, centerY)
                lineTo(centerX, centerY)
            }
            dispatch(service, path, TAP_DURATION_MS, "Center tap")
        }

        private fun scroll(towardTop: Boolean) {
            val service = instance ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - lastGestureAt < GESTURE_COOLDOWN_MS) return
            lastGestureAt = now
            val metrics = service.resources.displayMetrics
            val x = metrics.widthPixels * 0.52f
            val path = Path().apply {
                if (towardTop) {
                    moveTo(x, metrics.heightPixels * 0.25f)
                    lineTo(x, metrics.heightPixels * 0.75f)
                } else {
                    moveTo(x, metrics.heightPixels * 0.75f)
                    lineTo(x, metrics.heightPixels * 0.25f)
                }
            }
            dispatch(service, path, SCROLL_DURATION_MS, "Vertical gesture")
        }

        private fun dispatch(
            service: ScrollAccessibilityService,
            path: Path,
            durationMs: Long,
            gestureName: String
        ) {
            try {
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                    .build()
                val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        Log.i(TAG, "$gestureName completed")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "$gestureName cancelled")
                    }
                }, null)
                if (!accepted) Log.e(TAG, "System rejected $gestureName")
            } catch (error: RuntimeException) {
                Log.e(TAG, "Could not dispatch $gestureName", error)
            }
        }

        private const val GESTURE_COOLDOWN_MS = 500L
        private const val SCROLL_DURATION_MS = 320L
        private const val TAP_DURATION_MS = 80L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "onServiceConnected; service instance registered")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Log.w(TAG, "onUnbind; clearing service instance")
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.w(TAG, "onDestroy; clearing service instance")
        if (instance === this) instance = null
        super.onDestroy()
    }

}
