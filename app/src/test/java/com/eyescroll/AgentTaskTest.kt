package com.eyescroll

import android.graphics.Rect
import com.eyescroll.Check.Status
import com.eyescroll.LlmCommandAgent.Action
import com.eyescroll.LlmCommandAgent.Finding
import com.eyescroll.LlmCommandAgent.RequestContext
import com.eyescroll.LlmCommandAgent.Review
import com.eyescroll.LlmCommandAgent.Step
import com.eyescroll.ScrollAccessibilityService.Companion.ScreenNode
import com.eyescroll.ScrollAccessibilityService.Companion.ScreenSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AgentTaskTest {
    private val node = ScreenNode(
        "0", null, "TextView", "Sent", "", Rect(0, 0, 9, 9), false, false, false, false, false, true, false, false, false, "ab"
    )

    private class Brain(vararg steps: Step) : AgentBrain {
        val steps = ArrayDeque(steps.toList())
        val assessments = ArrayDeque<() -> List<Finding>>()
        var safe = true
        var issuesSeen = emptyList<String>()
        var requirementsSeen = emptyList<String>()
        override fun nextStep(command: String, context: RequestContext, screen: ScreenSnapshot, memory: AgentMemory, installedApps: List<String>): Step {
            issuesSeen = memory.openIssues
            return steps.removeFirst()
        }
        override fun review(command: String, context: RequestContext, action: Action, screen: ScreenSnapshot, memory: AgentMemory) = Review(safe, "why")
        override fun assess(command: String, context: RequestContext, answer: String, screen: ScreenSnapshot, memory: AgentMemory): List<Finding> {
            requirementsSeen = memory.requirements
            return assessments.removeFirst()()
        }
    }

    private inner class Host : AgentHost {
        val performed = mutableListOf<Action>()
        val touches = mutableListOf<Boolean>()
        /** What is on screen; each action moves on to the next one. */
        val screens = ArrayDeque<ScreenSnapshot>()
        val followUps = ArrayDeque<String>()
        var result = AgentHost.Result.DONE
        var questions = 0
        var allow = true
        var current = true
        var plan = emptyList<PlanStep>()
        var checks = emptyList<Check>()
        override fun isCurrent() = current
        override fun takeFollowUps() = followUps.toList().also { followUps.clear() }
        override fun hasFollowUps() = followUps.isNotEmpty()
        override fun screen() = screens.firstOrNull() ?: ScreenSnapshot("app", 9, 9, listOf(node))
        override fun isAllowed(action: Action) = true
        override fun perform(action: Action, asTouch: Boolean) = result.also { performed += action; touches += asTouch; if (it == AgentHost.Result.DONE) screens.removeFirstOrNull() }
        override fun showPlan(plan: List<PlanStep>) { this.plan = plan }
        override fun showProgress(step: Int, message: String) = Unit
        override fun showChecks(checks: List<Check>) { this.checks = checks }
        override fun ask(step: Int, summary: String, reason: String): Boolean { questions++; return allow }
        override fun settle(before: ScreenSnapshot) = screen()
        override fun pause() { screens.removeFirstOrNull() }
        override fun log(phase: String, text: String) = Unit
    }

    private val home = Action("home")
    private fun act(action: Action = home, requirements: List<String> = emptyList()) =
        Step(false, "Working", action, plan = listOf(PlanStep("Send it", PlanStep.State.ACTIVE)), requirements = requirements)
    private val done = Step(true, "Sent it", null)
    private fun found(status: Status, vararg evidence: String) = { listOf(Finding(1, status, "because", evidence.toList())) }
    private fun run(brain: Brain, host: Host, askEveryStep: Boolean = false, checkResult: Boolean = true, reviewEveryStep: Boolean = false) =
        AgentTask(brain, host, "send it", emptyList(), emptyList(), emptyList(), askEveryStep, checkResult, reviewEveryStep).run()

    @Test fun `finishes when the evidence holds`() {
        val brain = Brain(act(requirements = listOf("It was sent")), done).apply { assessments += found(Status.SATISFIED, "node:0", "step:1") }
        val host = Host()
        val outcome = run(brain, host)!!
        assertTrue(outcome.success)
        assertEquals("Sent it", outcome.message)
        assertEquals(PlanStep.State.DONE, host.plan.single().state)
        assertEquals("It was sent", host.checks.single().requirement)
    }

    @Test fun `made-up evidence sends the agent back to work`() {
        val brain = Brain(act(), done, act(), done).apply {
            assessments += found(Status.SATISFIED, "node:0.7", "step:9", "fact:1", "nonsense")
            assessments += found(Status.SATISFIED, "step:3")
        }
        val host = Host()
        assertTrue(run(brain, host)!!.success)
        assertEquals(2, host.performed.size)
        assertTrue(brain.issuesSeen.single().startsWith("send it: unknown"))
    }

    @Test fun `an action that did not run is not evidence`() {
        val brain = Brain(act(), done, done).apply { repeat(2) { assessments += found(Status.SATISFIED, "step:1") } }
        val outcome = run(brain, Host().apply { result = AgentHost.Result.STALE })!!
        assertFalse(outcome.success)
        assertEquals("I couldn't confirm: send it", outcome.message)
    }

    @Test fun `a requirement the check skipped stays open`() {
        val brain = Brain(act(requirements = listOf("One", "Two")), done, done).apply { repeat(2) { assessments += found(Status.SATISFIED, "node:0") } }
        val outcome = run(brain, Host())!!
        assertEquals("I couldn't confirm: Two", outcome.message)
    }

    @Test fun `requirements only change when the user adds something`() {
        val host = Host()
        val brain = Brain(act(requirements = listOf("One", "Two")), act(requirements = listOf("One")), done).apply {
            assessments += { listOf(1, 2).map { Finding(it, Status.SATISFIED, "", listOf("node:0")) } }
        }
        assertTrue(run(brain, host)!!.success)
        assertEquals(listOf("One", "Two"), brain.requirementsSeen)

        val adding = object : AgentHost by Host() {
            var calls = 0
            override fun takeFollowUps() = if (++calls == 2) listOf("and Three") else emptyList()
        }
        val second = Brain(act(requirements = listOf("One")), act(), done).apply {
            assessments += { listOf(1, 2).map { Finding(it, Status.SATISFIED, "", listOf("node:0")) } }
        }
        AgentTask(second, adding, "send it", emptyList(), emptyList(), emptyList(), false, true, false).run()
        assertEquals(listOf("One", "and Three"), second.requirementsSeen)
    }

    @Test fun `a check that could not be made is reported, not hidden`() {
        val brain = Brain(act(), done).apply { assessments += { throw IOException("offline") } }
        val outcome = run(brain, Host())!!
        assertTrue(outcome.success)
        assertTrue(outcome.message.contains("couldn't double-check"))
    }

    @Test fun `giving up is a failure and skips the check`() {
        val outcome = run(Brain(Step(true, "I can't do that", null, achieved = false)), Host())!!
        assertFalse(outcome.success)
        assertEquals("I can't do that", outcome.message)
    }

    @Test fun `asks before every step that changes something`() {
        val host = Host().apply { allow = false }
        val outcome = run(Brain(act(Action("wait", durationMs = 300)), act()), host, askEveryStep = true)!!
        assertEquals(1, host.questions)
        assertEquals(listOf("wait"), host.performed.map { it.type })
        assertFalse(outcome.success)
    }

    @Test fun `asks when the review rejects a step, and stops when cancelled`() {
        val host = Host()
        assertTrue(run(Brain(act(), done).apply { safe = false }, host, checkResult = false, reviewEveryStep = true)!!.success)
        assertEquals(1, host.questions)
        assertNull(run(Brain(act()), Host().apply { current = false }))
    }

    private class Scripted(vararg replies: String) : LlmCommandAgent(EyeScrollSettings.LlmConfig("https://example.com", "m", "k")) {
        val replies = ArrayDeque(replies.toList())
        val sent = mutableListOf<JSONObject>()
        override fun chat(system: String, user: String): String { sent += JSONObject(user); return replies.removeFirst() }
    }
    private val screen = ScreenSnapshot("app", 9, 9, listOf(node))

    @Test fun `reads plans and asks once more after a broken reply`() {
        val good = """```json
            {"plan":[{"goal":"Open it","state":"done"},{"goal":"Send","state":"odd"},{"goal":""}],"requirements":["Sent"],"facts":["Price 5"],
             "done":false,"summary":"Going home","action":{"type":"home"}}
            ```"""
        val agent = Scripted("{\"done\":false,\"action\":{\"type\":\"fly\"}}", good)
        val step = agent.nextStep("send it", RequestContext(), screen, AgentMemory(), listOf("Mail"))
        assertEquals("home", step.action!!.type)
        assertEquals(listOf(PlanStep("Open it", PlanStep.State.DONE), PlanStep("Send", PlanStep.State.TODO)), step.plan)
        assertEquals(listOf("Sent"), step.requirements)
        assertEquals(listOf("Price 5"), step.facts)
        assertTrue(agent.sent.last().getString("rejected_because").contains("unsupported"))

        val hopeless = Scripted("no", "still no")
        assertThrows(IllegalArgumentException::class.java) { hopeless.nextStep("x", RequestContext(), screen, AgentMemory(), emptyList()) }
    }

    @Test fun `reads the final check`() {
        val memory = AgentMemory().apply { requirements = listOf("Sent"); remember(listOf("Price 5", "Price 5", " ")) }
        assertEquals(1, memory.facts.size)
        val agent = Scripted("{\"requirements\":[{\"id\":1,\"status\":\"satisfied\",\"reason\":\"shown\",\"evidence\":[\"node:0\"]},{\"id\":2,\"status\":\"maybe\"}]}")
        val findings = agent.assess("send it", RequestContext(), "Sent it", screen, memory)
        assertEquals(Finding(1, Status.SATISFIED, "shown", listOf("node:0")), findings[0])
        assertEquals(Status.UNKNOWN, findings[1].status)
        assertEquals("Sent", agent.sent.single().getJSONArray("requirements").getJSONObject(0).getString("text"))
    }

    private fun button(label: String, selected: Boolean = false, viewId: String = "", id: String = "0.1") = ScreenNode(
        id, "0", "android.widget.ImageView", label, viewId, Rect(500, 600, 560, 660), true, false, false, false, true, true, false, selected, false, "s-$label"
    )
    private fun reel(liked: Boolean, likes: String = "7,319") = ScreenSnapshot(
        "com.instagram.android", 576, 1280, listOf(node, button("Like", liked, "com.instagram.android:id/like_button"), button(likes, id = "0.2"))
    )
    /** The first reply the user's model gave to "like this reel": finished, with the tap still to do. */
    private val finishingTap = """{"plan":[{"goal":"Like the current reel","state":"done"}],"requirements":["Like the currently open reel on Instagram"],"facts":[],
        "done":true,"achieved":true,"summary":"Liked the current reel on Instagram.","action":{"type":"click_node","node_id":"0.1","reason":"Tap the Like button"}}"""

    private fun runWith(agent: LlmCommandAgent, host: Host) =
        AgentTask(agent, host, "like this reel", emptyList(), emptyList(), emptyList(), false, true, false).run()!!

    @Test fun `liking a reel takes one call`() {
        val agent = Scripted(finishingTap)
        val host = Host().apply { screens += listOf(reel(false), reel(true, "7,320")) }
        val outcome = runWith(agent, host)
        assertTrue(outcome.success)
        assertEquals("Liked the current reel on Instagram.", outcome.message)
        assertEquals(listOf("click_node"), host.performed.map { it.type })
        assertEquals(1, agent.sent.size)
        assertEquals(Status.SATISFIED, host.checks.single().status)
    }

    @Test fun `a tap without a visible switch is checked once by the model`() {
        val agent = Scripted(finishingTap, """{"requirements":[{"id":1,"status":"satisfied","reason":"count went up","evidence":["node:0.2"]}]}""")
        val host = Host().apply { screens += listOf(reel(false), reel(false, "7,320")) }
        assertTrue(runWith(agent, host).success)
        assertEquals(2, agent.sent.size)
        assertTrue(agent.sent.last().getJSONArray("steps_taken").getString(0).contains("“7,319” became “7,320”"))
    }

    @Test fun `never taps a switch back off`() {
        val tap = """{"requirements":["Liked"],"summary":"Liking the reel","action":{"type":"click_node","node_id":"0.1"}}"""
        val agent = Scripted(tap, tap, """{"requirements":[{"id":1,"status":"satisfied","reason":"selected","evidence":["node:0.1"]}]}""")
        val host = Host().apply { screens += listOf(reel(false), reel(true)) }
        assertTrue(runWith(agent, host).success)
        assertEquals(1, host.performed.size)
    }

    @Test fun `an ignored tap is retried once as a real touch and then given up`() {
        val tap = """{"requirements":["Liked"],"summary":"Liking the reel","action":{"type":"click_node","node_id":"0.1"}}"""
        val agent = Scripted(tap, tap, tap)
        val host = Host().apply { screens += List(4) { reel(false) } }
        val outcome = runWith(agent, host)
        assertFalse(outcome.success)
        assertEquals("Nothing happened when I tried: Liking the reel", outcome.message)
        assertEquals(listOf(false, true), host.touches)
        assertEquals(3, agent.sent.size)
        assertTrue(agent.sent.last().getJSONArray("recent_actions").getString(0).contains("nothing visible changed"))
    }

    @Test fun `a finishing tap that the app ignored is retried as a real touch`() {
        val unmet = """{"requirements":[{"id":1,"status":"unmet","reason":"still Like","evidence":["node:0.1"]}]}"""
        val agent = Scripted(finishingTap, unmet, finishingTap)
        val host = Host().apply { screens += listOf(reel(false), reel(false), reel(true)) }
        assertTrue(runWith(agent, host).success)
        assertEquals(listOf(false, true), host.touches)
    }

    @Test fun `the same id on a new screen is a different control`() {
        val open = """{"requirements":["Pranjay is chosen"],"summary":"Opening","action":{"type":"click_node","node_id":"0.1"}}"""
        val choose = """{"done":true,"summary":"Chose Pranjay","action":{"type":"click_node","node_id":"0.1"}}"""
        val agent = Scripted(open, choose, """{"requirements":[{"id":1,"status":"satisfied","reason":"selected","evidence":["node:0.1"]}]}""")
        fun sheet(chosen: Boolean) = ScreenSnapshot("com.instagram.android", 576, 1280, listOf(node, button("Pranjay", chosen)))
        val host = Host().apply { screens += listOf(reel(false), sheet(false), sheet(true)) }
        val outcome = runWith(agent, host)
        assertTrue(outcome.success)
        assertEquals("Chose Pranjay", outcome.message)
        assertEquals(2, host.performed.size)
    }

    @Test fun `only risky steps are reviewed`() {
        fun risky(action: Action, app: String = "com.instagram.android", vararg nodes: ScreenNode) = StepRisk.needsReview(action, ScreenSnapshot(app, 9, 9, nodes.toList()))
        val tap = Action("click_node", nodeId = "0.1")
        assertFalse(risky(tap, nodes = arrayOf(button("Like"))))
        assertFalse(risky(tap, nodes = arrayOf(button("Pranjay"))))
        assertFalse(risky(Action("open_app", value = "Instagram")))
        assertFalse(risky(Action("set_text", nodeId = "0.1"), nodes = arrayOf(button("Search"))))
        assertTrue(risky(tap, nodes = arrayOf(button("Send"))))
        assertTrue(risky(tap, nodes = arrayOf(button("Go", viewId = "com.shop:id/place_order_button"))))
        assertTrue("the label can sit on a child", risky(tap, nodes = arrayOf(button("", id = "0.1"), button("Delete chat", id = "0.1.0"))))
        assertTrue("or on the pressed parent", risky(Action("click_node", nodeId = "0.1.0"), nodes = arrayOf(button("Pay now"), button("Icon", id = "0.1.0").copy(clickable = false, parentId = "0.1"))))
        assertTrue("unlabeled", risky(tap, nodes = arrayOf(button(""))))
        assertTrue("other scripts", risky(tap, nodes = arrayOf(button("भेजें"))))
        assertTrue("payment app", risky(tap, "com.phonepe.app", button("Next")))
        assertTrue("the model says so", risky(tap.copy(sensitive = true), nodes = arrayOf(button("Senden"))))
        assertTrue("missing", risky(tap))
    }

    @Test fun `a risky step still needs approval when the review rejects it`() {
        val tap = """{"requirements":["Sent"],"summary":"Sending","action":{"type":"click_node","node_id":"0.1"}}"""
        val agent = Scripted(tap, """{"safe":false,"reason":"Not asked for"}""")
        val host = Host().apply { allow = false; screens += ScreenSnapshot("app", 9, 9, listOf(button("Send"))) }
        assertFalse(runWith(agent, host).success)
        assertEquals(1, host.questions)
        assertTrue(host.performed.isEmpty())
    }

    @Test fun `sends a compact tree`() {
        val sent = reel(true).toJson().getJSONArray("nodes")
        assertEquals("like_button", sent.getJSONObject(1).getString("view_id"))
        assertTrue(sent.getJSONObject(1).getBoolean("selected"))
        assertFalse(sent.getJSONObject(1).has("checked") || sent.getJSONObject(1).has("signature"))
        val empty = button("").copy(clickable = false)
        assertEquals(0, ScreenSnapshot("app", 9, 9, listOf(empty)).toJson().getJSONArray("nodes").length())
    }

    @Test fun `falls back when a model has no reasoning option`() {
        val asked = mutableListOf<Boolean>()
        val config = EyeScrollSettings.LlmConfig("https://example.com/chat", "plain-model", "k")
        fun agent() = object : LlmCommandAgent(config) {
            override fun post(endpoint: java.net.URL, payload: JSONObject): Pair<Int, String> {
                asked += payload.has("reasoning_effort")
                return if (asked.last()) 400 to "{\"error\":{\"message\":\"Unrecognized argument\"}}" else 200 to "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}"
            }
        }
        agent().checkConnection()
        agent().checkConnection()
        assertEquals(listOf(true, false, false), asked)
    }

    @Test fun `records calls as JSON without the API key`() {
        val config = EyeScrollSettings.LlmConfig("https://api.example.com/v1/chat", "fast-model", "sk-secret")
        val recording = RequestRecording("like this reel", Heard(listOf("like this reel", "like this deal"), "like this reel"), config)
        val agent = object : LlmCommandAgent(config, onCall = recording::add) {
            var calls = 0
            override fun chat(system: String, user: String) = if (calls++ == 0) finishingTap else error("bad key sk-secret")
        }
        agent.nextStep("like this reel", RequestContext(), reel(false), AgentMemory(), emptyList())
        assertThrows(IllegalStateException::class.java) { agent.review("like this reel", RequestContext(), home, reel(false), AgentMemory()) }
        recording.add("Step 1", "click_node: nothing visible changed")
        val text = recording.toJson("Liked it", true)
        assertFalse(text.contains("sk-secret"))
        val json = JSONObject(text)
        assertEquals("api.example.com", json.getString("provider"))
        assertEquals(2, json.getInt("ai_calls"))
        assertEquals("like this deal", json.getJSONObject("heard").getJSONArray("readings").getString(1))
        val timeline = json.getJSONArray("timeline")
        assertEquals("like this reel", timeline.getJSONObject(0).getJSONObject("sent").getString("user_request"))
        assertEquals(finishingTap, timeline.getJSONObject(0).getString("received"))
        assertTrue(timeline.getJSONObject(1).getString("error").contains("[API key]"))
        assertTrue(json.getJSONObject("prompts").getString("Planner").contains("reasoning engine"))
    }

    @Test fun `saves, shares and deletes recordings`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        assertNull(Recordings.shareIntent(context, null))
        val first = Recordings.save(context, "{}")
        Thread.sleep(5)
        Recordings.save(context, "{}")
        assertEquals(2, Recordings.count.value)
        @Suppress("DEPRECATION") fun sent(name: String?) = Recordings.shareIntent(context, name)!!.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE, sent(null).action)
        assertTrue(sent(first).clipData!!.getItemAt(0).uri.toString().endsWith(first))
        Recordings.deleteAll(context)
        assertEquals(0, Recordings.count.value)
    }

    private fun sheet(vararg nodes: ScreenNode) = ScreenSnapshot("com.instagram.android", 576, 1280, listOf(node, *nodes))
    private val searchField = button("Search", id = "0.3").copy(editable = true)
    private val openSheet = """{"summary":"Opening","action":{"type":"click_node","node_id":"0.1"},
        "next":[{"type":"set_text","label":"Search","value":"Pranjay"},{"type":"click_node","label":"Pranjay"},{"type":"click_node","label":"Send"}]}"""

    @Test fun `runs the steps it was told in advance but asks again before sending`() {
        val send = """{"done":true,"summary":"Sent the reel to Pranjay","action":{"type":"click_node","node_id":"0.5"}}"""
        val agent = Scripted(
            openSheet, send, """{"safe":true,"reason":"asked for"}""",
            """{"requirements":[{"id":1,"status":"satisfied","reason":"sheet closed after Send","evidence":["step:4"]}]}"""
        )
        val contact = button("Pranjay", id = "0.4")
        val sendButton = button("Send", id = "0.5")
        val host = Host().apply {
            screens += listOf(reel(false), sheet(searchField), sheet(searchField, contact), sheet(searchField, contact.copy(selected = true), sendButton), reel(false))
        }
        val outcome = runWith(agent, host)
        assertTrue(outcome.message, outcome.success)
        assertEquals(listOf("0.1", "0.3", "0.4", "0.5"), host.performed.map { it.nodeId })
        assertEquals("Pranjay", host.performed[1].value)
        assertEquals("plan, plan the send, review, check", 4, agent.sent.size)
    }

    @Test fun `a planned step needs exactly one matching control`() {
        fun find(type: String, label: String, vararg nodes: ScreenNode) = sheet(*nodes).resolve(LlmCommandAgent.Planned(type, label))?.id
        val row = button("", id = "0.4")
        val name = button("Pranjay", id = "0.4.0").copy(clickable = false, parentId = "0.4")
        assertEquals("0.4", find("click_node", "pranjay", row, name))
        assertNull(find("click_node", "Pranjay", button("Pranjay", id = "0.4"), button("Pranjay", id = "0.5")))
        assertNull(find("click_node", "Pranjay", button("Pranjay Sharma")))
        assertEquals("0.3", find("set_text", "Search", searchField))
        assertNull("never types into some other field", find("set_text", "Search", searchField.copy(label = "Write a message")))
        assertNull(find("drag_node", "Search", searchField))
    }

    @Test fun `asks again when a planned control never appears`() {
        val agent = Scripted(openSheet, """{"done":true,"achieved":false,"summary":"I can't find Pranjay"}""")
        val host = Host().apply { screens += listOf(reel(false)) + List(12) { sheet(button("Create story")) } }
        assertEquals("I can't find Pranjay", runWith(agent, host).message)
        assertEquals(1, host.performed.size)
        assertEquals(2, agent.sent.size)
    }

    private fun early(agent: LlmCommandAgent, screen: ScreenSnapshot) = EarlyPlan(
        "like this reel",
        java.util.concurrent.FutureTask { EarlyPlan.make(agent, "like this reel", RequestContext(), screen, emptyList(), false) }.apply { run() }
    )
    private fun runEarly(agent: LlmCommandAgent, host: Host, plan: EarlyPlan) =
        AgentTask(agent, host, "like this reel", emptyList(), emptyList(), emptyList(), false, true, false, plan).run()!!

    @Test fun `uses the plan made while the user was still speaking`() {
        val agent = Scripted(finishingTap)
        val host = Host().apply { screens += listOf(reel(false), reel(true)) }
        val plan = early(agent, reel(false))
        assertTrue("planning touches nothing", host.performed.isEmpty())
        assertTrue(runEarly(agent, host, plan).success)
        assertEquals(1, agent.sent.size)
        assertEquals(1, host.performed.size)
    }

    @Test fun `plans again when the screen changed meanwhile or the early plan failed`() {
        val agent = Scripted(finishingTap, finishingTap)
        val host = Host().apply { screens += listOf(reel(false), reel(true)) }
        assertTrue(runEarly(agent, host, early(agent, sheet(button("Home")))).success)
        assertEquals(2, agent.sent.size)
        val broken = Scripted("no", "still no", finishingTap)
        assertTrue(runEarly(broken, Host().apply { screens += listOf(reel(false), reel(true)) }, early(broken, reel(false))).success)
    }

    @Test fun `moves on as soon as the screen has reacted and stopped moving`() {
        fun waitFor(vararg after: ScreenSnapshot): Long {
            val shown = ArrayDeque(after.toList())
            var slept = 0L
            awaitSettled(reel(false), { if (shown.size > 1) shown.removeFirst() else shown.first() }, { slept += it })
            return slept
        }
        assertEquals(400L, waitFor(reel(true)))
        assertEquals("gives a silent app time", 850L, waitFor(reel(false)))
        assertEquals("waits out an animation", 700L, waitFor(sheet(button("A")), sheet(button("A", id = "0.2")), sheet(button("A", id = "0.3"))))
        assertEquals("but not forever", 1_150L, waitFor(*Array(20) { sheet(button("A", id = "0.$it")) }))
    }
}
