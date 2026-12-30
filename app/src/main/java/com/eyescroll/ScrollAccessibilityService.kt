package com.eyescroll

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Dispatches user-requested gestures and provides a structured accessibility tree for optional LLM planning. */
class ScrollAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var voiceBox: FloatingVoiceBox? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // The floating voice box is ours but is never the app the user is in.
            if (event.packageName == packageName && event.className?.startsWith(packageName) != true) return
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

        private val mutableConnected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = mutableConnected.asStateFlow()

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

        fun openSystemPanel(action: String): Boolean {
            val service = instance ?: return false
            val globalAction = when (action) {
                "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
                "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                else -> return false
            }
            return service.performGlobalAction(globalAction)
        }

        data class ScreenNode(
            val id: String,
            val parentId: String?,
            val className: String,
            val label: String,
            val viewId: String,
            val bounds: Rect,
            val clickable: Boolean,
            val longClickable: Boolean,
            val scrollable: Boolean,
            val editable: Boolean,
            val focusable: Boolean,
            val enabled: Boolean,
            val checked: Boolean,
            val selected: Boolean,
            val password: Boolean,
            val signature: String,
            /** Spoken state such as "Liked", when the app provides one. */
            val state: String = ""
        ) {
            /** False for pure layout, which only costs the model time to read. */
            val isInformative get() = label.isNotEmpty() || viewId.isNotEmpty() || state.isNotEmpty() ||
                clickable || longClickable || scrollable || editable || checked || selected || password

            /** Leaves out everything that is empty or false. The id already says where the node sits in the tree. */
            fun toJson(): JSONObject = JSONObject()
                .put("id", id)
                .put("class", className.substringAfterLast('.'))
                .put("bounds", JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom))
                .apply {
                    if (label.isNotEmpty()) put("label", label)
                    if (viewId.isNotEmpty()) put("view_id", viewId.substringAfter(":id/"))
                    if (state.isNotEmpty()) put("state", state)
                    if (clickable) put("clickable", true)
                    if (longClickable) put("long_clickable", true)
                    if (scrollable) put("scrollable", true)
                    if (editable) put("editable", true)
                    if (!enabled) put("disabled", true)
                    if (checked) put("checked", true)
                    if (selected) put("selected", true)
                    if (password) put("password", true)
                }
        }

        data class ScreenSnapshot(
            val packageName: String,
            val width: Int,
            val height: Int,
            val nodes: List<ScreenNode>
        ) {
            fun toJson(): JSONObject = JSONObject()
                .put("package", packageName)
                .put("screen", JSONArray().put(width).put(height))
                .put("nodes", JSONArray().apply { nodes.filter { it.isInformative }.forEach { put(it.toJson()) } })

            fun node(id: String): ScreenNode? = nodes.firstOrNull { it.id == id }

            fun contextFor(id: String): JSONArray {
                val target = node(id) ?: return JSONArray()
                val ancestors = generateSequence(target.parentId) { node(it)?.parentId }.toSet()
                return JSONArray().apply {
                    nodes.filter { it.id == target.id || it.id in ancestors }.forEach { put(it.toJson()) }
                }
            }
        }

        fun captureScreenTree(): ScreenSnapshot {
            val service = instance ?: return ScreenSnapshot("", 0, 0, emptyList())
            return service.runOnMain {
                // Some apps change a button without announcing it, and the cache would then show the old state.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
                val root = service.rootInActiveWindow
                    ?: return@runOnMain ScreenSnapshot(foregroundPackageName.orEmpty(), 0, 0, emptyList())
                val activePackage = root.packageName?.toString().orEmpty()
                val nodes = mutableListOf<ScreenNode>()
                try {
                    collectScreenNodes(root, "0", null, nodes)
                } finally {
                    root.recycle()
                }
                val metrics = service.resources.displayMetrics
                ScreenSnapshot(activePackage, metrics.widthPixels, metrics.heightPixels, nodes)
            } ?: ScreenSnapshot("", 0, 0, emptyList())
        }

        fun performScreenNodeAction(
            nodeId: String,
            expectedSignature: String,
            operation: String,
            value: String = "",
            direction: String = "",
            coordinates: List<Float> = emptyList()
        ): Boolean {
            val service = instance ?: return false
            return service.runOnMain {
                val root = service.rootInActiveWindow ?: return@runOnMain false
                try {
                    withNodeAtPath(root, nodeId) { node ->
                        if (nodeSignature(node) != expectedSignature || !node.isVisibleToUser || !node.isEnabled) return@withNodeAtPath false
                        when (operation) {
                            "click" -> clickNode(service, node)
                            "touch" -> tapBounds(service, Rect().also(node::getBoundsInScreen))
                            "long_click" -> longClickNode(service, node)
                            "set_text" -> setNodeText(node, value)
                            "scroll" -> scrollNode(service, node, direction)
                            "drag" -> dragNode(service, node, coordinates)
                            else -> false
                        }
                    }
                } finally {
                    root.recycle()
                }
            } ?: false
        }

        fun swipe(direction: String): Boolean {
            if (instance == null) return false
            return when (direction) {
                "up" -> scroll(towardTop = false)
                "down" -> scroll(towardTop = true)
                "left" -> swipeHorizontally(towardLeft = true)
                "right" -> swipeHorizontally(towardLeft = false)
                else -> false
            }
        }

        private fun collectScreenNodes(
            node: AccessibilityNodeInfo,
            id: String,
            parentId: String?,
            output: MutableList<ScreenNode>
        ) {
            if (output.size >= MAX_SCREEN_NODES || !node.isVisibleToUser) return
            val bounds = Rect().also(node::getBoundsInScreen)
            val editable = node.isEditable
            val password = node.isPassword
            val text = if (!editable && !password) node.text?.toString().orEmpty().take(MAX_LABEL_LENGTH) else ""
            val description = if (!password) node.contentDescription?.toString().orEmpty().take(MAX_LABEL_LENGTH) else ""
            val hint = node.hintText?.toString().orEmpty().take(MAX_LABEL_LENGTH)
            val label = listOf(text, description, hint).filter { it.isNotBlank() }.distinct().joinToString(" | ")
            val viewId = node.viewIdResourceName.orEmpty().take(MAX_LABEL_LENGTH)
            output.add(
                ScreenNode(
                    id = id,
                    parentId = parentId,
                    className = node.className?.toString().orEmpty(),
                    label = label,
                    viewId = viewId,
                    bounds = bounds,
                    clickable = node.isClickable,
                    longClickable = node.isLongClickable,
                    scrollable = node.isScrollable,
                    editable = editable,
                    focusable = node.isFocusable,
                    enabled = node.isEnabled,
                    checked = node.isChecked,
                    selected = node.isSelected,
                    password = password,
                    signature = nodeSignature(node),
                    state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !password) {
                        node.stateDescription?.toString().orEmpty().take(MAX_LABEL_LENGTH)
                    } else ""
                )
            )
            for (index in 0 until node.childCount) {
                if (output.size >= MAX_SCREEN_NODES) break
                val child = node.getChild(index) ?: continue
                try {
                    collectScreenNodes(child, "$id.$index", id, output)
                } finally {
                    child.recycle()
                }
            }
        }

        private fun nodeSignature(node: AccessibilityNodeInfo): String {
            val bounds = Rect().also(node::getBoundsInScreen)
            val editable = node.isEditable
            val password = node.isPassword
            val text = if (!editable && !password) node.text?.toString().orEmpty() else ""
            val description = if (!password) node.contentDescription?.toString().orEmpty() else ""
            val source = listOf(
                node.className?.toString().orEmpty(), node.viewIdResourceName.orEmpty(), text, description,
                "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}",
                node.hintText?.toString().orEmpty(), node.isClickable.toString(), node.isLongClickable.toString(),
                node.isScrollable.toString(), editable.toString(), node.isEnabled.toString()
            ).joinToString("|")
            return MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
                .take(SIGNATURE_BYTES).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        private fun withNodeAtPath(root: AccessibilityNodeInfo, nodeId: String, action: (AccessibilityNodeInfo) -> Boolean): Boolean {
            val parts = nodeId.split('.')
            if (parts.firstOrNull() != "0") return false
            var current = root
            var ownsCurrent = false
            try {
                for (index in parts.drop(1)) {
                    val childIndex = index.toIntOrNull() ?: return false
                    if (childIndex !in 0 until current.childCount) return false
                    val child = current.getChild(childIndex) ?: return false
                    if (ownsCurrent) current.recycle()
                    current = child
                    ownsCurrent = true
                }
                return action(current)
            } finally {
                if (ownsCurrent) current.recycle()
            }
        }

        private fun clickNode(service: ScrollAccessibilityService, node: AccessibilityNodeInfo): Boolean {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            var parent = node.parent
            while (parent != null) {
                if (parent.isClickable) {
                    val clicked = parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    val next = parent.parent
                    parent.recycle()
                    if (clicked) return true
                    parent = next
                } else {
                    val next = parent.parent
                    parent.recycle()
                    parent = next
                }
            }
            val bounds = Rect().also(node::getBoundsInScreen)
            return tapBounds(service, bounds)
        }

        private fun longClickNode(service: ScrollAccessibilityService, node: AccessibilityNodeInfo): Boolean {
            if (node.isLongClickable && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
            var parent = node.parent
            while (parent != null) {
                if (parent.isLongClickable) {
                    val clicked = parent.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                    val next = parent.parent
                    parent.recycle()
                    if (clicked) return true
                    parent = next
                } else {
                    val next = parent.parent
                    parent.recycle()
                    parent = next
                }
            }
            val bounds = Rect().also(node::getBoundsInScreen)
            return dispatchPath(service, pointPath(bounds), LONG_PRESS_MS, "Long press")
        }

        private fun setNodeText(node: AccessibilityNodeInfo, value: String): Boolean {
            if (!node.isEditable) return false
            return node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            )
        }

        private fun scrollNode(service: ScrollAccessibilityService, node: AccessibilityNodeInfo, direction: String): Boolean {
            val forward = direction == "down" || direction == "right"
            if (node.isScrollable) {
                val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                if (node.performAction(action)) return true
            }
            val bounds = Rect().also(node::getBoundsInScreen)
            if (bounds.width() <= 1 || bounds.height() <= 1) return false
            val path = Path()
            when (direction) {
                // A scroll direction describes content movement, opposite to the finger movement.
                "up" -> { path.moveTo(bounds.exactCenterX(), bounds.top + bounds.height() * 0.2f); path.lineTo(bounds.exactCenterX(), bounds.top + bounds.height() * 0.8f) }
                "down" -> { path.moveTo(bounds.exactCenterX(), bounds.top + bounds.height() * 0.8f); path.lineTo(bounds.exactCenterX(), bounds.top + bounds.height() * 0.2f) }
                "left" -> { path.moveTo(bounds.left + bounds.width() * 0.2f, bounds.exactCenterY()); path.lineTo(bounds.left + bounds.width() * 0.8f, bounds.exactCenterY()) }
                "right" -> { path.moveTo(bounds.left + bounds.width() * 0.8f, bounds.exactCenterY()); path.lineTo(bounds.left + bounds.width() * 0.2f, bounds.exactCenterY()) }
                else -> return false
            }
            return dispatchPath(service, path, SCROLL_DURATION_MS, "Node scroll")
        }

        private fun dragNode(service: ScrollAccessibilityService, node: AccessibilityNodeInfo, coordinates: List<Float>): Boolean {
            if (coordinates.size != 4 || coordinates.any { it !in 0f..1f }) return false
            val bounds = Rect().also(node::getBoundsInScreen)
            if (bounds.width() <= 1 || bounds.height() <= 1) return false
            val path = Path().apply {
                moveTo(bounds.left + bounds.width() * coordinates[0], bounds.top + bounds.height() * coordinates[1])
                lineTo(bounds.left + bounds.width() * coordinates[2], bounds.top + bounds.height() * coordinates[3])
            }
            return dispatchPath(service, path, DRAG_DURATION_MS, "Node drag")
        }

        private fun tapBounds(service: ScrollAccessibilityService, bounds: Rect): Boolean {
            if (bounds.width() <= 1 || bounds.height() <= 1) return false
            return dispatchPath(service, pointPath(bounds), TAP_DURATION_MS, "Node tap")
        }

        private fun pointPath(bounds: Rect) = Path().apply {
            moveTo(bounds.exactCenterX(), bounds.exactCenterY())
            lineTo(bounds.exactCenterX(), bounds.exactCenterY())
        }

        private fun dispatchPath(service: ScrollAccessibilityService, path: Path, duration: Long, name: String): Boolean {
            return try {
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
                    .build()
                val accepted = send(service, gesture, duration)
                if (!accepted) Log.w(TAG, "System rejected $name")
                accepted
            } catch (error: RuntimeException) {
                Log.e(TAG, "Could not perform $name", error)
                false
            }
        }

        /** Sends a gesture, letting it pass through the floating voice box when that is on screen. */
        private fun send(
            service: ScrollAccessibilityService,
            gesture: GestureDescription,
            durationMs: Long,
            callback: AccessibilityService.GestureResultCallback? = null
        ): Boolean {
            val box = service.voiceBox?.takeIf { it.isShowing } ?: return service.dispatchGesture(gesture, callback, null)
            service.mainHandler.post {
                box.setTouchable(false)
                service.mainHandler.postDelayed({
                    if (!service.dispatchGesture(gesture, callback, null)) Log.w(TAG, "System rejected gesture")
                }, WINDOW_UPDATE_MS)
                service.mainHandler.postDelayed({ box.setTouchable(true) }, WINDOW_UPDATE_MS + durationMs + WINDOW_UPDATE_MS)
            }
            return true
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

        private fun scroll(towardTop: Boolean): Boolean {
            val service = instance ?: return false
            val now = SystemClock.elapsedRealtime()
            if (now - lastGestureAt < GESTURE_COOLDOWN_MS) return false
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
            return dispatch(service, path, SCROLL_DURATION_MS, "Vertical gesture")
        }

        private fun swipeHorizontally(towardLeft: Boolean): Boolean {
            val service = instance ?: return false
            val now = SystemClock.elapsedRealtime()
            if (now - lastGestureAt < GESTURE_COOLDOWN_MS) return false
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
            return dispatch(service, path, SCROLL_DURATION_MS, "Horizontal gesture")
        }

        private fun dispatch(
            service: ScrollAccessibilityService,
            path: Path,
            durationMs: Long,
            gestureName: String
        ): Boolean {
            try {
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                    .build()
                val accepted = send(service, gesture, durationMs, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        Log.i(TAG, "$gestureName completed")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "$gestureName cancelled")
                    }
                })
                if (!accepted) Log.e(TAG, "System rejected $gestureName")
                return accepted
            } catch (error: RuntimeException) {
                Log.e(TAG, "Could not dispatch $gestureName", error)
                return false
            }
        }

        /** Time for the window manager to apply a flag change. */
        private const val WINDOW_UPDATE_MS = 60L
        private const val GESTURE_COOLDOWN_MS = 500L
        private const val SCROLL_DURATION_MS = 320L
        private const val TAP_DURATION_MS = 80L
        private const val MAIN_THREAD_WAIT_MS = 2_000L
        private const val MAX_SCREEN_NODES = 260
        private const val MAX_LABEL_LENGTH = 160
        private const val SIGNATURE_BYTES = 8
        private const val LONG_PRESS_MS = 800L
        private const val DRAG_DURATION_MS = 500L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        mutableConnected.value = true
        voiceBox = FloatingVoiceBox(this).also { it.attach() }
        Log.i(TAG, "onServiceConnected; service instance registered")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Log.w(TAG, "onUnbind; clearing service instance")
        voiceBox?.detach()
        voiceBox = null
        if (instance === this) {
            instance = null
            mutableConnected.value = false
            foregroundPackageName = null
        }
        // Does nothing when the user switched the service off.
        AccessibilityLink.heal(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.w(TAG, "onDestroy; clearing service instance")
        voiceBox?.detach()
        voiceBox = null
        if (instance === this) {
            instance = null
            mutableConnected.value = false
            foregroundPackageName = null
        }
        super.onDestroy()
    }

}
