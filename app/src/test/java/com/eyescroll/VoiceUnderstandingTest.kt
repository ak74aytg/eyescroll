package com.eyescroll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceUnderstandingTest {
    private val matcher = CommandMatcher("Bobby", listOf("instagram", "whatsapp", "youtube", "you tube", "gmail", "maps"))

    @Test fun `accepts the command when the open transcript is a mangled version of it`() {
        assertEquals("open instagram", matcher.arbitrate("open instagram", "deepen intern gram"))
        assertEquals("open whatsapp", matcher.arbitrate("open whatsapp", "open what's up"))
        assertEquals("up", matcher.arbitrate("up", "app"))
        assertEquals("volume down", matcher.arbitrate("volume down", ""))
    }

    @Test fun `does not squeeze a sentence into a command`() {
        assertNull(matcher.arbitrate("open instagram", "open instagram and like the first post"))
        assertNull(matcher.arbitrate("open instagram [unk]", "open instagram and"))
        assertNull(matcher.arbitrate("open maps", "what is the weather"))
        assertNull(matcher.arbitrate("next", "send it"))
    }

    @Test fun `resolves near misses and polite phrasing`() {
        assertEquals("open instagram", matcher.resolve("open in stock ram"))
        assertEquals("open whatsapp", matcher.resolve("can you open what's up please"))
        assertEquals("open youtube", matcher.resolve("launch the YouTube app"))
        assertEquals("close gmail", matcher.resolve("close mail"))
        assertEquals("next reel", matcher.resolve("next real"))
        assertEquals("scroll down", matcher.resolve("hey Bobby, scroll down"))
    }

    @Test fun `leaves other requests for the assistant`() {
        listOf("open the first message", "turn on wifi", "send mom a message on whatsapp", "go to settings", "")
            .forEach { assertNull(it, matcher.resolve(it)) }
    }

    @Test fun `strips a misheard wake phrase only`() {
        assertEquals("send hi to mom", matcher.stripWake("hey bobby send hi to mom"))
        assertEquals("send hi to mom", matcher.stripWake("hey bob be send hi to mom"))
        assertEquals("find a hobby shop", matcher.stripWake("find a hobby shop"))
        assertEquals("open instagram", matcher.stripWake("open instagram"))
    }

    @Test fun `splits brand names into dictionary words`() {
        assertEquals(listOf("youtube", "you tube"), LaunchableAppCatalog.spokenNames("YouTube"))
        assertEquals(listOf("maps"), LaunchableAppCatalog.spokenNames("Maps"))
    }

    /** Says a script of (partial, ended, result), one entry per chunk, then silence. */
    private class Script(vararg val steps: Pair<String, Boolean>) : SpeechDecoder {
        var at = -1
        override fun accept(samples: ShortArray, count: Int): Boolean { at++; return steps.getOrNull(at)?.second ?: false }
        override fun result() = steps.getOrNull(at)?.first.orEmpty()
        override fun partial() = steps.getOrNull(at)?.takeIf { !it.second }?.first.orEmpty()
        override fun reset() = Unit
        override fun close() = Unit
    }

    private val events = mutableListOf<String>()
    private fun run(chunks: Int, constrained: SpeechDecoder, open: SpeechDecoder, transcriber: RequestTranscriber? = null) {
        val assembler = UtteranceAssembler(constrained, { open }, { transcriber }, matcher, object : UtteranceAssembler.Listener {
            override fun onConstrained(text: String) { events += "constrained:$text" }
            override fun onWake() { events += "wake" }
            override fun onInterim(text: String) { events += "interim:$text" }
            override fun onCommand(command: String) { events += "command:$command" }
            override fun onRequest(heard: Heard) { events += "request:${heard.transcripts}" }
            override fun onPause(text: String, fallback: String) { events += "pause:$text" }
            override fun onNothingHeard() { events += "nothing" }
            override fun onFalseWake() { events += "false wake" }
        })
        assembler.dictationAllowed = true
        repeat(chunks) { assembler.feed(ShortArray(1600), 1600) }
    }

    @Test fun `wake opens dictation and a garbled command still runs`() {
        run(
            30,
            Script("hey" to false, "hey bobby" to false, "hey bobby" to false, "hey bobby open instagram" to false, "hey bobby open instagram" to true),
            Script("" to false, "" to false, "" to false, "deepen intern gram" to false, "deepen in term gram" to true)
        )
        assertEquals(listOf("wake", "interim:deepen intern gram", "interim:deepen in term gram", "command:open instagram"), events)
    }

    @Test fun `prefers the better transcript for open requests`() {
        val better = object : RequestTranscriber {
            override val partial = "text Priya I'm late"
            override fun write(samples: ShortArray, count: Int) = Unit
            override fun finish(onResult: (List<String>) -> Unit) = onResult(listOf("text Priya I'm late"))
            override fun cancel() = Unit
        }
        run(
            40,
            Script("hey bobby" to false, "hey bobby" to false, *Array(40) { "hey bobby [unk]" to false }),
            Script("" to false, "" to false, "tex pre a i'm late" to false, *Array(40) { "tex pre a i'm late" to false }),
            better
        )
        assertEquals("request:[text priya i m late, tex pre a i m late]", events.last())
    }

    @Test fun `stops waiting when nobody speaks`() {
        run(110, Script("hey bobby" to false, "hey bobby" to false), Script())
        assertEquals(listOf("wake", "nothing"), events)
    }

    @Test fun `drops the request when the wake phrase was a false alarm`() {
        run(
            40,
            Script("hey bobby" to false, "hey bobby" to false, *Array(40) { "[unk]" to false }),
            Script("" to false, "" to false, *Array(40) { "keys on the table" to false })
        )
        assertEquals("false wake", events.last())
        assertEquals(emptyList<String>(), events.filter { it.startsWith("request") || it.startsWith("command") })
    }

    @Test fun `background talk before the wake phrase is never dictated`() {
        run(20, Script(*Array(5) { "[unk]" to false }, "[unk]" to true), Script(*Array(20) { "private talk" to false }))
        assertEquals(listOf("constrained:[unk]"), events)
    }

    /** A transcriber whose text depends on the audio it was given. */
    private class Phone(private val finals: List<String>, private val live: (chunks: Int) -> String, private val endsAt: Int = Int.MAX_VALUE) : RequestTranscriber {
        var chunks = 0
        override val partial get() = live(chunks)
        override val ended get() = chunks >= endsAt
        override fun write(samples: ShortArray, count: Int) { chunks++ }
        override fun finish(onResult: (List<String>) -> Unit) = onResult(finals)
        override fun cancel() = Unit
    }
    private fun waking(chunks: Int) = Script("hey bobby" to false, "hey bobby" to false, *Array(chunks) { "hey bobby [unk]" to false })

    @Test fun `an empty final result does not replace what was on screen`() {
        run(
            40, waking(40), Script(*Array(3) { "" to false }, *Array(40) { "send in israel to grandeur" to false }),
            Phone(emptyList(), { "send this real to pranjay" })
        )
        assertEquals("request:[send this real to pranjay, send in israel to grandeur]", events.last())
    }

    @Test fun `the better transcriber hears the whole request even when Vosk finds its first word late`() {
        val phone = Phone(emptyList(), { if (it > 20) "send this reel to pranjay" else "" })
        run(60, waking(60), Script(*Array(30) { "" to false }, *Array(30) { "israel to" to false }), phone)
        assertEquals("interim:send this reel to pranjay", events[1])
        assertEquals("request:[send this reel to pranjay, israel to]", events.last())
    }

    @Test fun `a request with a pause in it is joined`() {
        val phones = ArrayDeque(listOf(Phone(emptyList(), { "send this reel" }, endsAt = 10), Phone(listOf("to Pranjay"), { "to pran" })))
        val open = Script(*Array(12) { "send this reel" to false }, *Array(40) { "send this reel to branch" to false })
        val assembler = UtteranceAssembler(waking(60), { open }, { phones.removeFirstOrNull() }, matcher, object : UtteranceAssembler.Listener {
            override fun onConstrained(text: String) = Unit
            override fun onWake() = Unit
            override fun onInterim(text: String) = Unit
            override fun onCommand(command: String) = Unit
            override fun onRequest(heard: Heard) { events += heard.transcripts.first() }
            override fun onNothingHeard() = Unit
            override fun onFalseWake() = Unit
        })
        assembler.dictationAllowed = true
        repeat(60) { assembler.feed(ShortArray(1600), 1600) }
        assertEquals(listOf("send this reel to pranjay"), events)
    }

    @Test fun `ranks the readings of real failed requests`() {
        fun best(finals: List<String>, live: String, vosk: String) = CommandMatcher.rank(finals, live, vosk).first()
        assertEquals("send the still to pra", best(emptyList(), "send the still to pra", "send a shield to kinda"))
        assertEquals("spend this rel tu pra", best(emptyList(), "spend this rel tu pra", "standard israel to grandeur"))
        assertEquals("send this reel to pranjay", best(listOf("send this reel to pranjay"), "spend this rel tu pra", "standard israel to grandeur"))
        assertEquals("send this reel to pranjay", best(listOf("send this reel to pranjay"), "send this", ""))
        // Results that lost the end or became something else.
        assertEquals("send this real to pranjay", best(listOf("send this"), "send this real to pranjay", ""))
        assertEquals("send this real to pranjay", best(listOf("standard israel to grandeur"), "send this real to pranjay", ""))
        assertEquals("send this real to pranjay", best(listOf("send in israel to grandeur"), "send this real to pranjay", ""))
        assertEquals("send a failed to canada", best(emptyList(), "", "send a failed to canada"))
    }

    @Test fun `a stray guess does not become a command`() {
        assertEquals(false, CommandMatcher.isPlausibleReading("next reel", "like this reel"))
        assertEquals(true, CommandMatcher.isPlausibleReading("open instagram", "open in stock ram"))
    }

    @Test fun `reports a pause once, well before the request ends`() {
        val talk = Script(*Array(3) { "" to false }, *Array(60) { "like this reel" to false })
        run(12, waking(60), talk)
        assertEquals(listOf("wake", "interim:like this reel", "pause:like this reel"), events)
        events.clear()
        run(40, waking(60), Script(*Array(3) { "" to false }, *Array(60) { "like this reel" to false }))
        assertEquals(1, events.count { it.startsWith("pause") })
        assertEquals("request:[like this reel]", events.last())
    }

    @Test fun `does not report a pause for a direct command or an unconfirmed wake phrase`() {
        run(12, Script("hey bobby" to false, "hey bobby" to false, *Array(40) { "hey bobby open instagram" to false }), Script(*Array(3) { "" to false }, *Array(40) { "deepen intern gram" to false }))
        run(12, Script("hey bobby" to false, "hey bobby" to false, *Array(40) { "[unk]" to false }), Script(*Array(3) { "" to false }, *Array(40) { "keys on the table" to false }))
        assertEquals(emptyList<String>(), events.filter { it.startsWith("pause") })
    }
}
