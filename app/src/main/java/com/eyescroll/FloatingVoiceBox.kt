package com.eyescroll

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.eyescroll.ui.VoiceBox
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Hosts [VoiceBox] in an accessibility overlay window, which can sit over any app without the separate "display over
 * other apps" permission. Main thread only.
 */
internal class FloatingVoiceBox(private val service: AccessibilityService) : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private var touchable = true
    private var editing by mutableStateOf(false)
    private var shown by mutableStateOf(false)
    val isShowing get() = view != null

    fun attach() {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
        lifecycleScope.launch {
            Assistant.state.map { it.floating }.distinctUntilChanged().collectLatest { wanted ->
                if (wanted) open()
                else if (!editing) dismiss()
            }
        }
    }

    fun detach() {
        close()
        registry.currentState = Lifecycle.State.DESTROYED
    }

    /** With false, touches reach the app underneath. */
    fun setTouchable(value: Boolean) {
        touchable = value
        updateWindow()
    }

    private suspend fun dismiss() {
        shown = false
        delay(EXIT_MS)
        close()
    }

    private fun open() {
        shown = true
        if (view != null) return
        val created = ComposeView(service).apply {
            setViewTreeLifecycleOwner(this@FloatingVoiceBox)
            setViewTreeSavedStateRegistryOwner(this@FloatingVoiceBox)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val state by Assistant.state.collectAsState()
                VoiceBox(
                    state, Assistant.level.collectAsState(), visible = shown, editing = editing,
                    onEdit = {
                        Assistant.controls?.beginEditing()
                        changeEditing(true)
                    },
                    onSubmit = { text ->
                        changeEditing(false)
                        // Let the app underneath become the active window again before the agent reads it.
                        lifecycleScope.launch {
                            delay(FOCUS_RETURN_MS)
                            Assistant.controls?.submit(text)
                        }
                    },
                    onClose = {
                        changeEditing(false)
                        Assistant.controls?.cancel()
                        if (!Assistant.state.value.floating) lifecycleScope.launch { dismiss() }
                    },
                    onAnswer = { Assistant.controls?.answer(it) }
                )
            }
        }
        try {
            windowManager.addView(created, layout())
            view = created
        } catch (error: RuntimeException) {
            Log.w("EyeScrollVoiceBox", "Could not show the voice box", error)
        }
    }

    private fun changeEditing(value: Boolean) {
        if (editing == value) return
        editing = value
        updateWindow()
    }

    private fun updateWindow() {
        view?.let { windowManager.updateViewLayout(it, layout()) }
    }

    private fun close() {
        view?.let { windowManager.removeView(it) }
        view = null
        editing = false
        touchable = true
    }

    private fun layout(): WindowManager.LayoutParams {
        val density = service.resources.displayMetrics.density
        val width = minOf(service.resources.displayMetrics.widthPixels, (MAX_WIDTH_DP * density).toInt())
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        // Without focus the app underneath stays active, so the agent keeps reading that app and not this box.
        if (!editing) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            // The keyboard takes the lower half while editing.
            gravity = (if (editing) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            y = ((if (editing) 48 else 20) * density).toInt()
            title = "EyeScroll voice box"
        }
    }

    private companion object {
        const val EXIT_MS = 300L
        const val FOCUS_RETURN_MS = 350L
        const val MAX_WIDTH_DP = 460
    }
}
