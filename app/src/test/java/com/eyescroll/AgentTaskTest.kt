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
        override fun screen() = ScreenSnapshot("app", 9, 9, listOf(node))
        override fun isAllowed(action: Action) = true
        override fun perform(action: Action) = result.also { performed += action }
        override fun showPlan(plan: List<PlanStep>) { this.plan = plan }
        override fun showProgress(step: Int, message: String) = Unit
        override fun showChecks(checks: List<Check>) { this.checks = checks }
        override fun ask(step: Int, summary: String, reason: String): Boolean { questions++; return allow }
        override fun settle() = Unit
        override fun log(phase: String, text: String) = Unit
    }

    private val home = Action("home")
    private fun act(action: Action = home, requirements: List<String> = emptyList()) =
        Step(false, "Working", action, plan = listOf(PlanStep("Send it", PlanStep.State.ACTIVE)), requirements = requirements)
    private val done = Step(true, "Sent it", null)
    private fun found(status: Status, vararg evidence: String) = { listOf(Finding(1, status, "because", evidence.toList())) }
    private fun run(brain: Brain, host: Host, askEveryStep: Boolean = false, checkResult: Boolean = true) =
        AgentTask(brain, host, "send it", emptyList(), emptyList(), emptyList(), askEveryStep, checkResult).run()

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
        val brain = Brain(act(), done, done, done).apply { repeat(3) { assessments += found(Status.SATISFIED, "step:1") } }
        val outcome = run(brain, Host().apply { result = AgentHost.Result.STALE })!!
        assertFalse(outcome.success)
        assertEquals("I couldn't confirm: send it", outcome.message)
    }

    @Test fun `a requirement the check skipped stays open`() {
        val brain = Brain(act(requirements = listOf("One", "Two")), done, done, done).apply { repeat(3) { assessments += found(Status.SATISFIED, "node:0") } }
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
        AgentTask(second, adding, "send it", emptyList(), emptyList(), emptyList(), false, true).run()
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
        assertTrue(run(Brain(act(), done).apply { safe = false }, host, checkResult = false)!!.success)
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
}
