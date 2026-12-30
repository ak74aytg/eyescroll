package com.eyescroll

import com.eyescroll.ScrollAccessibilityService.Companion.ScreenNode
import com.eyescroll.ScrollAccessibilityService.Companion.ScreenSnapshot

/**
 * Decides, without a model call, whether a step can do harm and needs the separate review. When in doubt it does:
 * unlabeled controls, labels that are not in a Latin script, and everything in payment, settings and install screens.
 */
internal object StepRisk {
    fun needsReview(action: LlmCommandAgent.Action, screen: ScreenSnapshot): Boolean {
        if (action.sensitive || action.type == "drag_node") return true
        if (action.type !in TOUCHING) return false
        val app = screen.packageName.lowercase()
        if (GUARDED_APPS.any { it in app }) return true
        val target = screen.node(action.nodeId) ?: return true
        if (target.password) return true
        if (action.type == "set_text") return false
        // The label of a button often sits on a child, and a tap on that child presses the button.
        val button = generateSequence(target) { screen.node(it.parentId ?: return@generateSequence null) }
            .firstOrNull { it.clickable } ?: target
        val parts = screen.nodes.filter { it.id == target.id || it.id == button.id || it.id.startsWith("${button.id}.") }
        val label = parts.joinToString(" ") { "${it.label} ${it.state}" }
        if (label.none(Char::isLetterOrDigit) || label.any { it.isLetter() && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }) return true
        val names = parts.joinToString(" ") { it.viewId.substringAfter(":id/") }
        return "$label $names".lowercase().split(Regex("[^\\p{L}]+")).any { it in SENSITIVE_WORDS }
    }

    private val TOUCHING = setOf("click_node", "long_click_node", "set_text")
    private val GUARDED_APPS = listOf(
        "pay", "bank", "wallet", "paisa", "upi", "phonepe", "bhim", "trading", "crypto", "broker",
        "com.android.settings", "packageinstaller", "permissioncontroller", "com.android.vending"
    )
    private val SENSITIVE_WORDS = setOf(
        "send", "share", "post", "publish", "submit", "reply", "repost", "forward", "invite", "call", "dial", "answer",
        "pay", "buy", "purchase", "order", "checkout", "transfer", "donate", "tip", "bid", "book", "reserve", "subscribe", "unsubscribe",
        "delete", "remove", "erase", "clear", "reset", "discard", "archive", "leave", "uninstall", "install", "update",
        "block", "unblock", "report", "follow", "unfollow", "unfriend", "request", "accept", "decline", "reject",
        "agree", "allow", "deny", "approve", "authorize", "authorise", "confirm", "apply", "enable", "disable", "deactivate",
        "yes", "ok", "okay", "continue", "proceed", "done", "cancel", "sign", "login", "logout", "log", "register", "verify"
    )
}

/** Finds the control that a [LlmCommandAgent.Planned] step means. Null unless exactly one fits. */
internal fun ScreenSnapshot.resolve(planned: LlmCommandAgent.Planned): ScreenNode? {
    val wanted = LaunchableAppCatalog.normalize(planned.label)
    val usable = nodes.filter { it.enabled && !it.password }
    fun named(node: ScreenNode) = wanted.isNotEmpty() && node.label.split(" | ").any { LaunchableAppCatalog.normalize(it) == wanted }
    // The only field on screen is not good enough: a search text could end up in a message.
    if (planned.type == "set_text") return usable.filter { it.editable && named(it) }.singleOrNull()
    if (planned.type != "click_node") return null
    // A button and the text inside it are one control.
    fun button(node: ScreenNode) = generateSequence(node) { it.parentId?.let(::node) }.firstOrNull { it.clickable } ?: node
    return usable.filter(::named).map(::button).distinctBy { it.id }.singleOrNull()
}

/**
 * Waits until the screen has reacted to an action and stopped moving, or [MAX_SETTLE_MS] at most. A screen that shows no
 * reaction gets [QUIET_SETTLE_MS], because some apps answer late.
 */
internal fun awaitSettled(before: ScreenSnapshot, capture: () -> ScreenSnapshot, sleep: (Long) -> Unit): ScreenSnapshot {
    var waited = FIRST_LOOK_MS
    sleep(FIRST_LOOK_MS)
    var last = capture()
    while (waited < MAX_SETTLE_MS) {
        val reacted = !last.looksLike(before)
        if (!reacted && waited >= QUIET_SETTLE_MS) break
        sleep(LOOK_AGAIN_MS)
        waited += LOOK_AGAIN_MS
        val now = capture()
        val still = now.looksLike(last)
        last = now
        if (still && reacted) break
    }
    return last
}

private fun ScreenSnapshot.looksLike(other: ScreenSnapshot): Boolean =
    packageName == other.packageName && nodes.size == other.nodes.size && nodes.indices.all { index ->
        val a = nodes[index]
        val b = other.nodes[index]
        a.id == b.id && a.bounds == b.bounds && a.selected == b.selected && a.checked == b.checked && a.state == b.state &&
            a.enabled == b.enabled && (a.label == b.label || (ScreenChange.isClock(a.label) && ScreenChange.isClock(b.label)))
    }

private const val FIRST_LOOK_MS = 250L
private const val LOOK_AGAIN_MS = 150L
private const val QUIET_SETTLE_MS = 850L
private const val MAX_SETTLE_MS = 1_150L

/** What one action visibly did, worked out from the screens before and after it. */
internal class ScreenChange private constructor(
    val text: String,
    /** The tapped control itself changed, for example from unselected to selected. */
    val onTarget: Boolean,
    /** The tapped control switched on or off, so the same tap again would undo it. */
    val toggled: Boolean,
    /** Something meaningful changed, here or elsewhere on the screen. */
    val happened: Boolean
) {
    companion object {
        fun between(before: ScreenSnapshot, after: ScreenSnapshot, targetId: String): ScreenChange {
            if (after.nodes.isEmpty()) return ScreenChange("the new screen could not be read", false, false, true)
            if (before.packageName != after.packageName) return ScreenChange("now in ${after.packageName}", false, false, true)

            val target = before.node(targetId)
            val now = after.node(targetId)
            if (target != null && now != null && now.bounds == target.bounds) {
                before.nodes.filter { it.id == targetId || it.id.startsWith("$targetId.") || it.id == target.parentId }.forEach { old ->
                    val new = after.node(old.id)?.takeIf { it.className == old.className && it.viewId == old.viewId } ?: return@forEach
                    flip(old, new)?.let { return ScreenChange(it, true, old.selected != new.selected || old.checked != new.checked, true) }
                }
            }

            val relabeled = before.nodes.mapNotNull { old ->
                val new = after.node(old.id) ?: return@mapNotNull null
                if (old.viewId == new.viewId && old.label != new.label && !isClock(old.label) && !isClock(new.label)) old.label to new.label else null
            }
            val known = before.nodes.mapTo(HashSet()) { it.label }
            val appeared = after.nodes.map { it.label }.filter { it.isNotBlank() && it !in known && !isClock(it) }.distinct()
            val shown = after.nodes.mapTo(HashSet()) { it.label }
            val vanished = before.nodes.any { it.label.isNotBlank() && it.label !in shown && !isClock(it.label) }
            val same = if (target != null && now != null) "the tapped control looks the same; " else ""
            return when {
                relabeled.size in 1..2 && appeared.size <= 2 ->
                    ScreenChange(same + relabeled.joinToString { (old, new) -> "${quote(old)} became ${quote(new)}" }, false, false, true)
                appeared.isNotEmpty() -> ScreenChange("the screen now also shows " + appeared.take(MAX_LABELS).joinToString { quote(it) }, false, false, true)
                vanished -> ScreenChange("part of the screen closed", false, false, true)
                before.nodes.map { it.id to it.bounds } != after.nodes.map { it.id to it.bounds } -> ScreenChange("${same}only positions moved", false, false, false)
                else -> ScreenChange("nothing visible changed", false, false, false)
            }
        }

        private fun flip(old: ScreenNode, new: ScreenNode): String? {
            val name = quote(old.label.ifBlank { old.viewId.substringAfter(":id/") })
            return when {
                old.selected != new.selected -> "$name is ${if (new.selected) "now" else "no longer"} selected"
                old.checked != new.checked -> "$name is ${if (new.checked) "now" else "no longer"} checked"
                old.state != new.state -> "$name went from ${quote(old.state)} to ${quote(new.state)}"
                old.label != new.label && !isClock(old.label) && !isClock(new.label) -> "$name became ${quote(new.label)}"
                else -> null
            }
        }

        /** Playback times change on their own and say nothing about the action. */
        fun isClock(label: String) = CLOCK.containsMatchIn(label)
        private fun quote(label: String) = if (label.isBlank()) "nothing" else "“${label.take(MAX_QUOTE)}”"
        private val CLOCK = Regex("\\d:\\d\\d")
        private const val MAX_LABELS = 5
        private const val MAX_QUOTE = 40
    }
}
