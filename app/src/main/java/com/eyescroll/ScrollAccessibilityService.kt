package com.eyescroll

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Dispatches user-requested gestures and exposes visible labels only when optional LLM planning is requested. */
class ScrollAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            foregroundPackageName = event.packageName?.toString()
            Log.v(TAG, "Foreground window changed: package=${event.packageName}")
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted by system")
    }

    companion object {
        @Volatile private var instance: ScrollAccessibilityService? = null
        @Volatile private var foregroundPackageName: String? = null
        @Volatile private var lastGestureAt = 0L
        private const val TAG = "EyeScrollA11y"

        fun isConnected(): Boolean = instance != null

        fun scrollUp() = scroll(towardTop = true)
        fun scrollDown() = scroll(towardTop = false)
        fun swipeLeft() = swipeHorizontally(towardLeft = true)
        fun swipeRight() = swipeHorizontally(towardLeft = false)

        fun closeAppWithBack(packageName: String): Boolean {
            val service = instance ?: return false
            if (foregroundPackageName != packageName) return false
            return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }

        fun goBack(): Boolean = instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false

        fun goHome(): Boolean = instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) ?: false

        data class VisibleUiSnapshot(val packageName: String, val labels: List<String>)

        fun snapshotVisibleUi(): VisibleUiSnapshot {
            val service = instance ?: return VisibleUiSnapshot("", emptyList())
            return service.runOnMain {
                val root = service.rootInActiveWindow ?: return@runOnMain VisibleUiSnapshot(foregroundPackageName.orEmpty(), emptyList())
                val labels = mutableListOf<String>()
                try {
                    collectLabels(root, labels)
                } finally {
                    root.recycle()
                }
                VisibleUiSnapshot(foregroundPackageName.orEmpty(), labels.distinct().take(MAX_UI_LABELS))
            } ?: VisibleUiSnapshot("", emptyList())
        }

        fun tapVisibleText(target: String): Boolean {
            val service = instance ?: return false
            val normalizedTarget = LaunchableAppCatalog.normalize(target)
            if (normalizedTarget.isBlank()) return false
            return service.runOnMain {
                val root = service.rootInActiveWindow ?: return@runOnMain false
                try {
                    clickMatchingNode(root, normalizedTarget)
                } finally {
                    root.recycle()
                }
            } ?: false
        }

        private fun collectLabels(node: AccessibilityNodeInfo, labels: MutableList<String>) {
            if (labels.size >= MAX_UI_LABELS) return
            if (node.isVisibleToUser) {
                listOf(node.text, node.contentDescription).forEach { value ->
                    val label = value?.toString()?.trim().orEmpty()
                    if (label.isNotBlank() && label.length <= MAX_LABEL_LENGTH) labels.add(label)
                }
                for (index in 0 until node.childCount) {
                    val child = node.getChild(index) ?: continue
                    try {
                        collectLabels(child, labels)
                    } finally {
                        child.recycle()
                    }
                    if (labels.size >= MAX_UI_LABELS) break
                }
            }
        }

        private fun clickMatchingNode(node: AccessibilityNodeInfo, target: String): Boolean {
            if (!node.isVisibleToUser) return false
            val nodeText = LaunchableAppCatalog.normalize(node.text?.toString().orEmpty())
            val nodeDescription = LaunchableAppCatalog.normalize(node.contentDescription?.toString().orEmpty())
            if (nodeText == target || nodeDescription == target) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                val parent = node.parent
                if (parent != null) {
                    try {
                        if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    } finally {
                        parent.recycle()
                    }
                }
            }
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                try {
                    if (clickMatchingNode(child, target)) return true
                } finally {
                    child.recycle()
                }
            }
            return false
        }

        private fun <T> ScrollAccessibilityService.runOnMain(block: () -> T): T? {
            if (Looper.myLooper() == Looper.getMainLooper()) return block()
            var result: T? = null
            val latch = CountDownLatch(1)
            mainHandler.post {
                try {
                    result = block()
                } finally {
                    latch.countDown()
                }
            }
            if (!latch.await(MAIN_THREAD_WAIT_MS, TimeUnit.MILLISECONDS)) return null
            return result
        }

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

        private fun swipeHorizontally(towardLeft: Boolean) {
            val service = instance ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - lastGestureAt < GESTURE_COOLDOWN_MS) return
            lastGestureAt = now
            val metrics = service.resources.displayMetrics
            val y = metrics.heightPixels * 0.52f
            val path = Path().apply {
                if (towardLeft) {
                    moveTo(metrics.widthPixels * 0.82f, y)
                    lineTo(metrics.widthPixels * 0.18f, y)
                } else {
                    moveTo(metrics.widthPixels * 0.18f, y)
                    lineTo(metrics.widthPixels * 0.82f, y)
                }
            }
            dispatch(service, path, SCROLL_DURATION_MS, "Horizontal gesture")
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
        private const val MAIN_THREAD_WAIT_MS = 2_000L
        private const val MAX_UI_LABELS = 80
        private const val MAX_LABEL_LENGTH = 160
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "onServiceConnected; service instance registered")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Log.w(TAG, "onUnbind; clearing service instance")
        if (instance === this) {
            instance = null
            foregroundPackageName = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.w(TAG, "onDestroy; clearing service instance")
        if (instance === this) {
            instance = null
            foregroundPackageName = null
        }
        super.onDestroy()
    }

}
