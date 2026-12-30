package com.eyescroll

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the assistant is doing right now. The voice service writes it; the app and the floating box draw it. */
internal object Assistant {
    enum class Phase {
        OFF, PREPARING,
        /** Only the wake phrase is acted on. */
        SLEEPING,
        /** Direct commands work without the wake phrase. */
        READY,
        /** A request is being dictated. */
        LISTENING,
        THINKING, WORKING, CONFIRMING, DONE, PROBLEM
    }

    data class State(
        val phase: Phase = Phase.OFF,
        /** What the assistant believes the user said. */
        val heard: String = "",
        /** False while the transcript may still change. */
        val heardIsFinal: Boolean = false,
        val message: String = "",
        /** Model download progress, 0..100, or null when unknown. */
        val progress: Int? = null,
        val step: Int = 0,
        /** The agent's plan for the current request. */
        val plan: List<PlanStep> = emptyList(),
        val floating: Boolean = false,
        /** Name of the Bluetooth headphones whose microphone is in use, or blank for the phone's own. */
        val headset: String = ""
    ) {
        val isBusy get() = phase == Phase.THINKING || phase == Phase.WORKING || phase == Phase.CONFIRMING
    }

    /** Implemented by the running voice service. All calls are safe from the main thread. */
    interface Controls {
        fun listen()
        fun submit(text: String)
        fun beginEditing()
        fun cancel()
        fun answer(allow: Boolean)
    }

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** Microphone loudness, 0..1. Kept apart from [state] because it changes ten times a second. */
    private val mutableLevel = MutableStateFlow(0f)
    val level: StateFlow<Float> = mutableLevel.asStateFlow()

    @Volatile var controls: Controls? = null

    fun update(change: (State) -> State) = mutableState.update(change)
    fun setLevel(value: Float) { mutableLevel.value = value }
}
