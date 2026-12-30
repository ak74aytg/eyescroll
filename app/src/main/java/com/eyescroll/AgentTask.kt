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
    fun perform(action: LlmCommandAgent.Action): Result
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
    private val checkResult: Boolean
) {
    class Outcome(val success: Boolean, val message: String)

    private val memory = AgentMemory()
    private val additions = mutableListOf<String>()

    /** Returns null when the task was cancelled. */
    fun run(): Outcome? {
        var failedChecks = 0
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

            if (step.done) {
                if (host.hasFollowUps()) continue
                val message = step.summary.take(MAX_MESSAGE_LENGTH).ifBlank { "Done" }
                if (!step.achieved) return Outcome(false, message)
                if (!checkResult) return finished(message)
                host.showProgress(number, "Checking that it worked")
                val checks = check(context, message)
                if (!host.isCurrent()) return null
                if (host.hasFollowUps()) continue
                if (checks == null) return finished("$message (I couldn't double-check this)")
                host.showChecks(checks)
                val missing = checks.filter { it.status != Check.Status.SATISFIED }
                if (missing.isEmpty()) return finished(message)
                if (++failedChecks > MAX_FAILED_CHECKS) {
                    return Outcome(false, "I couldn't confirm: ${missing.first().requirement}".take(MAX_MESSAGE_LENGTH))
                }
                memory.openIssues = missing.map { "${it.requirement}: ${it.status.name.lowercase()}, ${it.reason}" }
                memory.history.add("$number: said it was finished, but the final check disagreed")
                continue
            }

            val action = step.action ?: error("The LLM did not provide the next action.")
            if (!host.isAllowed(action)) {
                return Outcome(false, "Turn on “${action.type.replace('_', ' ')}” in Settings to continue")
            }
            host.showProgress(number, step.summary)
            val review = brain.review(command, context, action, screen, memory)
            if (!host.isCurrent()) return null
            if (!review.safe || (askEveryStep && action.type !in READING_ACTIONS)) {
                val reason = if (review.safe) "You asked me to check each step with you." else review.reason
                host.log("Asked you", "${step.summary}\n$reason")
                val allowed = host.ask(number, step.summary, reason)
                if (!host.isCurrent()) return null
                host.log("Your answer", if (allowed) "Allowed" else "Not allowed")
                if (!allowed) return Outcome(false, "Stopped before: ${step.summary.take(100)}")
            }
            when (host.perform(action)) {
                AgentHost.Result.BLOCKED -> return Outcome(false, "Android blocked: ${step.summary.take(100)}")
                AgentHost.Result.STALE -> memory.history.add("$number: target changed; inspect the new screen")
                AgentHost.Result.DONE -> {
                    memory.history.add("$number: ${step.summary.take(100)} (${action.type})")
                    memory.performed.add(number)
                    if (action.type != "wait") host.settle()
                }
            }
        }
        return Outcome(false, "Paused after $MAX_STEPS steps to avoid a loop")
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
        const val MAX_FAILED_CHECKS = 2
        const val MAX_MESSAGE_LENGTH = 280
        /** Actions that only look around. */
        val READING_ACTIONS = setOf("wait", "scroll_node")
    }
}
