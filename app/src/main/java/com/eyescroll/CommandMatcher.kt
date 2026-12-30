package com.eyescroll

/**
 * Turns noisy speech transcripts into commands EyeScroll can run locally.
 *
 * Two recognizers hear the same audio: a constrained one that can only answer with known commands, and an
 * open-vocabulary one. Each is unreliable alone (the first squeezes any sentence into a command, the second turns
 * "open instagram" into "deepen intern gram"), so [arbitrate] accepts a command only when they roughly agree.
 */
internal class CommandMatcher(agentName: String, appNames: Collection<String>) {
    private val agent = LaunchableAppCatalog.normalize(agentName)
    val wakePhrase = "hey $agent"
    val pausePhrase = "bye $agent"

    private val commands: Set<String> = buildSet {
        addAll(SIMPLE_COMMANDS)
        addAll(DIALOG_COMMANDS)
        add(pausePhrase)
        appNames.forEach { add("open $it"); add("close $it") }
    }

    /** Returns the command when the constrained result is complete and plausible for what the open one heard. */
    fun arbitrate(constrained: String, open: String): String? {
        val command = LaunchableAppCatalog.normalize(constrained)
        if (command !in commands) return null
        val heard = stripWake(open)
        if (heard.isBlank() || isNoise(heard)) return command
        val commandWords = command.split(' ').size
        val heardWords = heard.split(' ').size
        // A long sentence is a request, even if it begins like a command.
        if (heardWords > commandWords + 2) return null
        // Open recognition of one lone word is close to random ("mute" comes back as "new"), so it carries no veto.
        if (commandWords == 1 && heardWords == 1) return command
        return command.takeIf { similarity(command, heard) >= AGREEMENT }
    }

    /** Resolves an open transcript to a local command, tolerating polite filler and small mishearings. */
    fun resolve(transcript: String): String? {
        val spoken = stripFiller(stripWake(transcript))
        if (spoken.isBlank()) return null
        if (spoken in commands) return spoken
        val rephrased = OPEN_VERBS.firstOrNull { spoken.startsWith("$it ") }
            ?.let { "open " + spoken.removePrefix("$it ").removePrefix("the ").removeSuffix(" app") } ?: spoken
        if (rephrased in commands) return rephrased
        if (rephrased.replace(" ", "").length < MIN_FUZZY_LENGTH) return null

        val words = rephrased.split(' ').size
        val ranked = commands.asSequence()
            .filter { it.replace(" ", "").length >= MIN_FUZZY_LENGTH && kotlin.math.abs(it.split(' ').size - words) <= 2 }
            .map { it to similarity(it, rephrased) }
            .sortedByDescending { it.second }
            .take(2).toList()
        val best = ranked.firstOrNull() ?: return null
        val runnerUp = ranked.getOrNull(1)?.second ?: 0f
        return best.first.takeIf { best.second >= FUZZY_MATCH && best.second - runnerUp >= FUZZY_MARGIN }
    }

    /** Removes a leading (possibly misheard) "hey <name>" so it never becomes part of the request. */
    fun stripWake(text: String): String {
        val words = LaunchableAppCatalog.normalize(text).split(' ').filter { it.isNotBlank() }
        var strip = 0
        var bestScore = 0f
        for (count in 1..minOf(agent.split(' ').size + 2, words.size)) {
            val prefix = words.take(count).joinToString(" ")
            val score = maxOf(
                similarity(prefix, wakePhrase).takeIf { it >= WAKE_MATCH } ?: 0f,
                similarity(prefix, agent).takeIf { it >= NAME_MATCH } ?: 0f
            )
            if (score > bestScore) { bestScore = score; strip = count }
        }
        return words.drop(strip).joinToString(" ")
    }

    private fun stripFiller(text: String): String {
        var result = text
        var changed = true
        while (changed) {
            changed = false
            for (filler in LEADING_FILLER) if (result.startsWith("$filler ")) {
                result = result.removePrefix("$filler "); changed = true
            }
            for (filler in TRAILING_FILLER) if (result.endsWith(" $filler")) {
                result = result.removeSuffix(" $filler"); changed = true
            }
        }
        return result
    }

    companion object {
        val SIMPLE_COMMANDS = listOf(
            "up", "down", "left", "right", "swipe left", "swipe right",
            "tap", "tap center", "tap the center", "tap the center of the screen", "tap the middle of the screen",
            "play", "pause", "stop", "start", "back", "go back", "go home", "mute", "volume up", "volume down", "close all",
            "next", "previous", "next reel", "next video", "previous reel", "previous video",
            "scroll up", "scroll down", "go up", "go down", "go to next reel", "go to next video",
            "go to previous reel", "go to previous video", "scroll to next reel", "scroll to previous reel",
            "scroll down a bit", "scroll down a little", "scroll up a bit", "scroll up a little"
        )

        /** Only meaningful while the assistant is working or asking something. */
        val DIALOG_COMMANDS = listOf("cancel", "yes", "no")

        private val OPEN_VERBS = listOf("open up", "open", "launch", "start", "go to")
        private val LEADING_FILLER = listOf("please", "can you", "could you", "would you", "okay", "ok")
        private val TRAILING_FILLER = listOf("please", "for me", "now", "thanks", "thank you")
        private val NOISE_WORDS = setOf("the", "a", "uh", "um", "huh", "hmm", "ah", "unk")

        private const val AGREEMENT = 0.4f
        private const val FUZZY_MATCH = 0.8f
        private const val FUZZY_MARGIN = 0.05f
        private const val WAKE_MATCH = 0.68f
        private const val NAME_MATCH = 0.75f
        private const val MIN_FUZZY_LENGTH = 6
        /** On real failed requests, polished text scored 0.85 or more and a different sentence 0.70 or less. */
        private const val SAME_SENTENCE = 0.78f
        private const val KEPT_LENGTH = 0.8f

        /** Vosk reports breaths and background hum as these filler words. */
        fun isNoise(text: String): Boolean =
            LaunchableAppCatalog.normalize(text).split(' ').all { it.isBlank() || it in NOISE_WORDS }

        fun dropLeadingNoise(text: String): String = text.split(' ').dropWhile { it in NOISE_WORDS }.joinToString(" ")

        /**
         * Orders the readings of one request, best first. [live] is what the user saw while speaking. A final result
         * may polish it, but one that lost words or says something else must not replace it. [fallback] is always last:
         * it comes from the weakest recognizer.
         */
        fun rank(finals: List<String>, live: String, fallback: String): List<String> {
            val top = finals.firstOrNull().orEmpty()
            val polished = live.isBlank() || (
                top.length >= live.length * KEPT_LENGTH &&
                    maxOf(similarity(top, live), similarity(top.take(live.length), live)) >= SAME_SENTENCE
                )
            return (if (polished) finals + live else listOf(live) + finals).plus(fallback).filter { it.isNotBlank() }.distinct()
        }

        /** True when [guess], a command found in a lower-ranked reading, could be what [best] was meant to be. */
        fun isPlausibleReading(guess: String, best: String): Boolean = guess == best || similarity(guess, best) >= SAME_SENTENCE

        /** 0..1 likeness that ignores word boundaries and averages spelling with sound. */
        fun similarity(first: String, second: String): Float {
            val a = first.replace(" ", "")
            val b = second.replace(" ", "")
            if (a.isEmpty() || b.isEmpty()) return 0f
            return (ratio(a, b) + ratio(soundKey(a), soundKey(b))) / 2f
        }

        private fun ratio(a: String, b: String): Float = 1f - distance(a, b).toFloat() / maxOf(a.length, b.length)

        private fun soundKey(text: String): String {
            val key = StringBuilder()
            text.replace("ph", "f").replace("ck", "k").forEach { char ->
                val sound = when (char) {
                    'a', 'e', 'i', 'o', 'u', 'y' -> 'a'
                    'c', 'g', 'q' -> 'k'
                    'd' -> 't'
                    'b' -> 'p'
                    'v' -> 'f'
                    'z', 'x' -> 's'
                    else -> char
                }
                if (key.isEmpty() || key.last() != sound) key.append(sound)
            }
            return key.toString()
        }

        private fun distance(a: String, b: String): Int {
            var previous = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val current = IntArray(b.length + 1)
                current[0] = i
                for (j in 1..b.length) {
                    val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] = minOf(substitution, previous[j] + 1, current[j - 1] + 1)
                }
                previous = current
            }
            return previous[b.length]
        }
    }
}
