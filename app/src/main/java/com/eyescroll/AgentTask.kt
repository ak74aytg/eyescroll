package com.eyescroll

import org.json.JSONException
import java.io.IOException

/** One outcome on the way to finishing a request, such as "Open the chat with Priya". */
internal data class PlanStep(val goal: String, val state: State) {
    enum class State { TODO, ACTIVE, DONE }
}

/** What the final check concluded about one thing the user asked for. */
internal data class Check(val requirement: String, val status: Status, val reason: String) {
    enum class Status { SATISFIED, UNMET, UNKNOWN }
}

/** The model's side of a task. It proposes and reports; [AgentTask] decides. */
internal interface AgentBrain {
    fun nextStep(
        command: String, context: LlmCommandAgent.RequestContext, screen: ScrollAccessibilityService.Companion.ScreenSnapshot,
        memory: AgentMemory, installedApps: List<String>
    ): LlmCommandAgent.Step

    fun review(
        command: String, context: LlmCommandAgent.RequestContext, action: LlmCommandAgent.Action,
        screen: ScrollAccessibilityService.Companion.ScreenSnapshot, memory: AgentMemory
    ): LlmCommandAgent.Review

    fun assess(
        command: String, context: LlmCommandAgent.RequestContext, answer: String,
        screen: ScrollAccessibilityService.Companion.ScreenSnapshot, memory: AgentMemory
    ): List<LlmCommandAgent.Finding>
}

/** The phone's and the user's side of a task. */
internal interface AgentHost {
    enum class Result { DONE, STALE, BLOCKED }

    /** False once the user cancelled or replaced the task. */
    fun isCurrent(): Boolean
    /** Things the user added since the last call. */
    fun takeFollowUps(): List<String>
    fun hasFollowUps(): Boolean
    fun screen(): ScrollAccessibilityService.Companion.ScreenSnapshot
    fun isAllowed(action: LlmCommandAgent.Action): Boolean
    /** [asTouch] sends a tap as a real touch, for apps that ignore the accessibility click. */
    fun perform(action: LlmCommandAgent.Action, asTouch: Boolean): Result
    fun showPlan(plan: List<PlanStep>)
    fun showProgress(step: Int, message: String)
    fun showChecks(checks: List<Check>)
    fun ask(step: Int, summary: String, reason: String): Boolean
    /** Waits for the screen to settle after an action. */
    fun settle()
    fun log(phase: String, text: String)
}

/** What a task remembers between steps, because each step only sees the screen as it is now. */
internal class AgentMemory {
    var plan: List<PlanStep> = emptyList()
    /** What must be true at the end. Fixed by the first plan, so the model cannot quietly drop one later. */
    var requirements: List<String> = emptyList()
    /** Exact values seen on earlier screens that later steps need. */
    val facts = mutableListOf<String>()
    /** Every step, numbered from 1. */
    val history = mutableListOf<String>()
    /** Numbers of the steps that really ran. Only these count as evidence. */
    val performed = mutableSetOf<Int>()
    /** What the last final check found missing. */
    var openIssues: List<String> = emptyList()

    fun remember(newFacts: List<String>) {
        newFacts.map { it.trim().take(MAX_FACT_LENGTH) }.distinct().filter { it.isNotEmpty() && it !in facts }.forEach(facts::add)
        while (facts.size > MAX_FACTS) facts.removeAt(0)
    }

    private companion object {
        const val MAX_FACTS = 16
        const val MAX_FACT_LENGTH = 240
    }
}

/**
 * Works through one spoken request: plan, act, and check the result against evidence before calling it done.
 *
 * The design follows NVIDIA's NOCA (github.com/NVIDIA/NOCA), scaled down to one phone: a short plan of outcomes instead
 * of taps, a ledger of facts between steps, approvals tied to one exact action, and a separate assessor whose evidence
 * is checked here and not taken on trust.
 */
internal class AgentTask(
    private val brain: AgentBrain,
    private val host: AgentHost,
    private val command: String,
    private val otherTranscripts: List<String>,
    private val earlierRequests: List<String>,
    private val installedApps: List<String>,
    private val askEveryStep: Boolean,
    private val checkResult: Boolean,
    /** Off: only steps that [StepRisk] finds risky get the separate review. */
    private val reviewEveryStep: Boolean
) {
    class Outcome(val success: Boolean, val message: String)

    private val memory = AgentMemory()
    private val additions = mutableListOf<String>()

    private class Performed(
        val action: LlmCommandAgent.Action, val change: ScreenChange,
        val target: ScrollAccessibilityService.Companion.ScreenNode?
    ) {
        /** Ids are only positions, so on a new screen the same id can be a different control. */
        fun isRepeatedBy(next: LlmCommandAgent.Action, screen: ScrollAccessibilityService.Companion.ScreenSnapshot): Boolean {
            if (!next.repeats(action)) return false
            val now = screen.node(next.nodeId) ?: return target == null
            return target != null && now.className == target.className && now.viewId == target.viewId && now.bounds == target.bounds &&
                (now.label == target.label || change.onTarget)
        }
    }
    /** Null [outcome] means cancelled. */
    private class End(val outcome: Outcome?)

    private var last: Performed? = null
    private var failedChecks = 0

    /** Returns null when the task was cancelled. */
    fun run(): Outcome? {
        var requirementsOpen = true
        for (number in 1..MAX_STEPS) {
            if (!host.isCurrent()) return null
            val added = host.takeFollowUps()
            if (added.isNotEmpty()) requirementsOpen = true
            additions += added
            val context = LlmCommandAgent.RequestContext(otherTranscripts, additions.toList(), earlierRequests)
            val screen = host.screen()
            val step = brain.nextStep(command, context, screen, memory, installedApps)
            if (!host.isCurrent()) return null
            if (requirementsOpen) {
                // A plan without requirements is still checked, against the user's own words.
                memory.requirements = step.requirements
                    .ifEmpty { memory.requirements.ifEmpty { listOf(command) } + added }.take(MAX_REQUIREMENTS)
                requirementsOpen = false
            }
            memory.remember(step.facts)
            if (step.plan.isNotEmpty() && step.plan != memory.plan) {
                memory.plan = step.plan
                host.showPlan(step.plan)
            }

            val message = step.summary.take(MAX_MESSAGE_LENGTH).ifBlank { "Done" }
            val action = step.action
            val previous = last?.takeIf { action != null && it.isRepeatedBy(action, screen) }
            // Next to "done", the action that just ran is an echo, and running it again could undo it. It is a deliberate
            // retry only after a check found the work undone, and if the tapped control did not change.
            val echo = step.done && previous != null && (previous.change.onTarget || memory.openIssues.isEmpty())
            if ((step.done && action == null) || echo || previous?.change?.toggled == true) {
                if (host.hasFollowUps()) continue
                if (!step.achieved) return Outcome(false, message)
                if (!checkResult) return finished(message)
                val end = confirm(number, context, message) ?: continue
                return end.outcome
            }
            if (action == null) error("The LLM did not provide the next action.")
            if (!host.isAllowed(action)) {
                return Outcome(false, "Turn on “${action.type.replace('_', ' ')}” in Settings to continue")
            }

            val ignored = previous?.takeIf { action.type in TAPS && !it.change.happened }
            if (ignored != null && ignored.action === lastTouch) {
                return Outcome(false, "Nothing happened when I tried: ${step.summary.take(100)}")
            }
            host.showProgress(number, step.summary)
            val risky = reviewEveryStep || StepRisk.needsReview(action, screen)
            val review = if (risky) brain.review(command, context, action, screen, memory) else LlmCommandAgent.Review(true, "")
            if (!host.isCurrent()) return null
            if (!review.safe || (askEveryStep && action.type !in READING_ACTIONS)) {
                val reason = if (review.safe) "You asked me to check each step with you." else review.reason
                host.log("Asked you", "${step.summary}\n$reason")
                val allowed = host.ask(number, step.summary, reason)
                if (!host.isCurrent()) return null
                host.log("Your answer", if (allowed) "Allowed" else "Not allowed")
                if (!allowed) return Outcome(false, "Stopped before: ${step.summary.take(100)}")
            }
            when (host.perform(action, asTouch = ignored != null)) {
                AgentHost.Result.BLOCKED -> return Outcome(false, "Android blocked: ${step.summary.take(100)}")
                AgentHost.Result.STALE -> { memory.history.add("$number: target changed; inspect the new screen"); continue }
                AgentHost.Result.DONE -> Unit
            }
            memory.performed.add(number)
            if (action.type == "wait") {
                memory.history.add("$number: waited")
                continue
            }
            host.settle()
            val change = ScreenChange.between(screen, host.screen(), action.nodeId)
            last = Performed(action, change, screen.node(action.nodeId))
            if (ignored != null) lastTouch = action
            // Typed text is kept out of the tree, so its arrival cannot be seen there.
            val effect = if (action.type == "set_text") "text entered" else change.text
            memory.history.add("$number: ${step.summary.take(100)} (${action.type}) → $effect")
            host.log("Step $number", "${action.type}: $effect")

            if (!step.done) continue
            if (!host.isCurrent()) return null
            if (host.hasFollowUps()) continue
            // The tapped switch itself changed, and that was all the user asked for: no need to ask the model again.
            if (change.onTarget && !risky && memory.requirements.size == 1 && memory.plan.size <= 1) {
                host.showChecks(memory.requirements.map { Check(it, Check.Status.SATISFIED, "") })
                return finished(message)
            }
            if (!checkResult) { if (change.happened) return finished(message) else continue }
            val end = confirm(number, context, message) ?: continue
            return end.outcome
        }
        return Outcome(false, "Paused after $MAX_STEPS steps to avoid a loop")
    }

    /** The last action that was sent as a real touch, because the first try changed nothing. */
    private var lastTouch: LlmCommandAgent.Action? = null

    /** Checks the result with the assessor. Null sends the agent back to work. */
    private fun confirm(number: Int, context: LlmCommandAgent.RequestContext, message: String): End? {
        host.showProgress(number, "Checking that it worked")
        val checks = check(context, message)
        if (!host.isCurrent()) return End(null)
        if (host.hasFollowUps()) return null
        if (checks == null) return End(finished("$message (I couldn't double-check this)"))
        host.showChecks(checks)
        val missing = checks.filter { it.status != Check.Status.SATISFIED }
        if (missing.isEmpty()) return End(finished(message))
        if (++failedChecks > MAX_FAILED_CHECKS) {
            return End(Outcome(false, "I couldn't confirm: ${missing.first().requirement}".take(MAX_MESSAGE_LENGTH)))
        }
        memory.openIssues = missing.map { "${it.requirement}: ${it.status.name.lowercase()}, ${it.reason}" }
        memory.history.add("$number: said it was finished, but the final check disagreed")
        return null
    }

    private fun finished(message: String): Outcome {
        val done = memory.plan.map { it.copy(state = PlanStep.State.DONE) }
        if (done != memory.plan) host.showPlan(done)
        return Outcome(true, message)
    }

    /** Null when the check itself could not be made, which says nothing about the task. */
    private fun check(context: LlmCommandAgent.RequestContext, answer: String): List<Check>? {
        val screen = host.screen()
        val findings = try {
            brain.assess(command, context, answer, screen, memory)
        } catch (error: IOException) {
            host.log("Final check failed", error.message.orEmpty()); return null
        } catch (error: JSONException) {
            host.log("Final check failed", error.message.orEmpty()); return null
        } catch (error: RuntimeException) {
            host.log("Final check failed", error.message.orEmpty()); return null
        }
        return memory.requirements.mapIndexed { index, requirement ->
            val finding = findings.firstOrNull { it.requirement == index + 1 }
            when {
                finding == null -> Check(requirement, Check.Status.UNKNOWN, "The check skipped this")
                finding.status == Check.Status.SATISFIED && finding.evidence.none { exists(it, screen) } ->
                    Check(requirement, Check.Status.UNKNOWN, "No evidence for this on the screen or in the steps taken")
                else -> Check(requirement, finding.status, finding.reason)
            }
        }
    }

    private fun exists(evidence: String, screen: ScrollAccessibilityService.Companion.ScreenSnapshot): Boolean {
        val id = evidence.substringAfter(':', "").trim()
        return when (evidence.substringBefore(':').trim()) {
            "node" -> screen.node(id) != null
            "step" -> id.toIntOrNull() in memory.performed
            "fact" -> (id.toIntOrNull() ?: 0) in 1..memory.facts.size
            // Some models leave out the "node:" prefix.
            else -> screen.node(evidence.trim()) != null
        }
    }

    private companion object {
        const val MAX_STEPS = 30
        const val MAX_REQUIREMENTS = 8
        /** Failed final checks that send the agent back to work. The next one ends the task as unconfirmed. */
        const val MAX_FAILED_CHECKS = 1
        const val MAX_MESSAGE_LENGTH = 280
        val TAPS = setOf("click_node", "long_click_node")
        /** Actions that only look around. */
        val READING_ACTIONS = setOf("wait", "scroll_node")
    }
}
