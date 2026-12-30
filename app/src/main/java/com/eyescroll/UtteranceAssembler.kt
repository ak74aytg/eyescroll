package com.eyescroll

/** The part of a speech decoder the assembler needs. Text is plain; "[unk]" marks out-of-grammar speech. */
internal interface SpeechDecoder : AutoCloseable {
    /** Returns true when the decoder detected the end of an utterance; [result] then holds its text. */
    fun accept(samples: ShortArray, count: Int): Boolean
    fun result(): String
    fun partial(): String
    fun reset()
}

/** A second, more accurate transcriber that hears one request. Calls may come from the audio thread. */
internal interface RequestTranscriber {
    /** Latest interim transcript, or blank. */
    val partial: String
    fun write(samples: ShortArray, count: Int)
    /** Ends the audio. [onResult] gets the transcripts, best first; the list is empty on failure. */
    fun finish(onResult: (List<String>) -> Unit)
    fun cancel()
}

/**
 * Routes one microphone stream. The constrained decoder always listens, so the wake phrase and direct commands work
 * the same with or without the LLM. The open decoder runs only while a request is being dictated.
 * [feed] must always be called from one thread.
 */
internal class UtteranceAssembler(
    private val constrained: SpeechDecoder,
    private val newOpenDecoder: () -> SpeechDecoder,
    private val newTranscriber: () -> RequestTranscriber?,
    private val matcher: CommandMatcher,
    private val listener: Listener
) : AutoCloseable {
    interface Listener {
        /** A complete result from the constrained decoder while nothing is being dictated. */
        fun onConstrained(text: String)
        fun onWake()
        fun onInterim(text: String)
        /** A direct command recognized during dictation. */
        fun onCommand(command: String)
        /** An open request: transcripts from best to worst. */
        fun onRequest(transcripts: List<String>)
        fun onNothingHeard()
        /** The last [onWake] was a mistake and should have no lasting effect. */
        fun onFalseWake()
    }

    /** With this on, the wake phrase opens dictation as soon as it is heard. */
    @Volatile var dictationAllowed = false
    @Volatile private var requested: Boolean? = null

    private var open: SpeechDecoder? = null
    private var transcriber: RequestTranscriber? = null
    private var dictating = false
    private var wakeStreak = 0
    private val history = ArrayDeque<ShortArray>()
    private var chunksSinceStart = 0
    private var quietChunks = 0
    private var finishedText = ""
    private var lastText = ""
    private var constrainedText = ""
    /** True after waking on an unfinished guess, until the constrained decoder's own result repeats it. */
    private var wakeInDoubt = false

    fun startDictation() { requested = true }
    fun stopDictation() { requested = false }

    fun feed(samples: ShortArray, count: Int) {
        history.addLast(samples.copyOf(count))
        while (history.size > HISTORY_CHUNKS) history.removeFirst()

        requested?.let { wanted ->
            requested = null
            if (wanted && !dictating) begin() else if (!wanted && dictating) end(cancelTranscriber = true)
        }

        val constrainedEnded = constrained.accept(samples, count)
        if (!dictating) {
            listenForCommands(constrainedEnded)
            return
        }
        chunksSinceStart++
        val decoder = open ?: return
        if (decoder.accept(samples, count)) {
            val text = decoder.result()
            if (!CommandMatcher.isNoise(text)) finishedText = "$finishedText $text".trim()
        }
        val partial = decoder.partial().takeUnless { CommandMatcher.isNoise(it) }.orEmpty()
        // Replayed audio starts mid-word, which the decoder hears as a stray "the" or "uh".
        val openText = CommandMatcher.dropLeadingNoise(matcher.stripWake("$finishedText $partial"))

        if (openText.isNotBlank() && transcriber == null) openTranscriber() else transcriber?.write(samples, count)
        val betterText = transcriber?.partial?.let(matcher::stripWake).orEmpty()
        val text = "$openText|$betterText"
        if (text != lastText) {
            lastText = text
            quietChunks = 0
            val shown = betterText.ifBlank { openText }
            if (shown.isNotBlank()) listener.onInterim(shown)
        } else quietChunks++

        if (constrainedEnded) {
            val result = constrained.result()
            if (wakeInDoubt && !confirmsWake(result)) return
            constrainedText = "$constrainedText ${matcher.stripWake(result)}".trim()
        }
        // Compare only once speech has settled: the open transcript is often revised at the end of an utterance.
        // In a noisy room the constrained decoder may miss the silence. Its partial counts only at the last moment,
        // because an unfinished "next reel" also looks like "next".
        val requestEnded = openText.isNotBlank() && (quietChunks >= REQUEST_QUIET_CHUNKS || chunksSinceStart >= MAX_REQUEST_CHUNKS)
        if (requestEnded && wakeInDoubt && !confirmsWake(constrained.partial())) return
        val command = when {
            requestEnded -> matcher.arbitrate("$constrainedText ${matcher.stripWake(constrained.partial())}", openText)
            quietChunks >= COMMAND_QUIET_CHUNKS -> matcher.arbitrate(constrainedText, openText)
            else -> null
        }
        when {
            command != null -> {
                end(cancelTranscriber = true)
                listener.onCommand(command)
            }
            requestEnded -> dispatch(openText)
            openText.isBlank() && chunksSinceStart >= NO_SPEECH_CHUNKS -> {
                end(cancelTranscriber = true)
                listener.onNothingHeard()
            }
        }
    }

    private fun listenForCommands(ended: Boolean) {
        if (ended) {
            wakeStreak = 0
            listener.onConstrained(constrained.result())
            return
        }
        if (!dictationAllowed) return
        // Require two chunks in a row: the decoder briefly guesses the wake phrase for similar sounds.
        val partial = LaunchableAppCatalog.normalize(constrained.partial())
        wakeStreak = if (partial.endsWith(matcher.wakePhrase)) wakeStreak + 1 else 0
        if (wakeStreak >= WAKE_CHUNKS) {
            begin()
            wakeInDoubt = true
            listener.onWake()
        }
    }

    /** Other talk can sound like the wake phrase for a moment. If so, drop it: it must never reach the LLM. */
    private fun confirmsWake(constrainedResult: String): Boolean {
        wakeInDoubt = false
        if (LaunchableAppCatalog.normalize(constrainedResult).contains(matcher.wakePhrase)) return true
        end(cancelTranscriber = true)
        listener.onFalseWake()
        return false
    }

    private fun begin() {
        dictating = true
        wakeInDoubt = false
        wakeStreak = 0
        chunksSinceStart = 0
        quietChunks = 0
        finishedText = ""
        lastText = "|"
        constrainedText = ""
        val decoder = open?.also { it.reset() } ?: newOpenDecoder().also { open = it }
        // The user may already be past the wake phrase, so replay the last moment of audio.
        history.takeLast(REPLAY_CHUNKS).forEach { decoder.accept(it, it.size) }
    }

    private fun openTranscriber() {
        val created = newTranscriber() ?: return
        transcriber = created
        history.takeLast(minOf(HISTORY_CHUNKS, chunksSinceStart + REPLAY_CHUNKS)).forEach { created.write(it, it.size) }
    }

    private fun dispatch(openText: String) {
        val better = transcriber
        end(cancelTranscriber = false)
        if (better == null) listener.onRequest(listOf(openText))
        else better.finish { transcripts ->
            val cleaned = transcripts.map(matcher::stripWake).filter { it.isNotBlank() }
            listener.onRequest((cleaned + openText).distinct())
        }
    }

    private fun end(cancelTranscriber: Boolean) {
        if (cancelTranscriber) transcriber?.cancel()
        transcriber = null
        dictating = false
        // The constrained decoder may still hold the tail of this request; do not run it as a command.
        constrained.reset()
        wakeStreak = 0
    }

    override fun close() {
        transcriber?.cancel()
        transcriber = null
        open?.close()
        open = null
        constrained.close()
    }

    companion object {
        /** Everything below counts chunks of this length. */
        const val CHUNK_MS = 100
        private const val HISTORY_CHUNKS = 15
        private const val REPLAY_CHUNKS = 3
        private const val WAKE_CHUNKS = 2
        private const val COMMAND_QUIET_CHUNKS = 7
        private const val REQUEST_QUIET_CHUNKS = 13
        private const val NO_SPEECH_CHUNKS = 100
        private const val MAX_REQUEST_CHUNKS = 300
    }
}
