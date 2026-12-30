package com.eyescroll

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Keeps a small, in-memory transcript of what was heard and done, for the Activity tab. */
internal object AgentConsoleStore {
    data class Reply(val phase: String, val text: String, val timestampMillis: Long)
    data class Session(
        val id: Long, val request: String, val startedAtMillis: Long, val replies: List<Reply>, val outcome: String,
        val plan: List<PlanStep> = emptyList(), val checks: List<Check> = emptyList(),
        /** File name of the saved recording, if there is one. */
        val recording: String? = null
    )

    private data class MutableSession(
        val id: Long,
        val request: String,
        val startedAtMillis: Long,
        val replies: MutableList<Reply> = mutableListOf(),
        var outcome: String = "",
        var plan: List<PlanStep> = emptyList(),
        var checks: List<Check> = emptyList(),
        var recording: String? = null
    )

    private val sessions = ArrayDeque<MutableSession>()
    private var nextId = 1L
    private val mutableFeed = MutableStateFlow<List<Session>>(emptyList())
    /** Newest first. */
    val feed: StateFlow<List<Session>> = mutableFeed.asStateFlow()

    @Synchronized
    fun start(request: String): Long {
        val session = MutableSession(nextId++, request.take(MAX_REQUEST_LENGTH), System.currentTimeMillis())
        sessions.addLast(session)
        while (sessions.size > MAX_SESSIONS) sessions.removeFirst()
        publish()
        return session.id
    }

    @Synchronized
    fun addReply(sessionId: Long, phase: String, text: String) {
        val session = sessions.firstOrNull { it.id == sessionId } ?: return
        session.replies.add(Reply(phase, text.take(MAX_REPLY_LENGTH), System.currentTimeMillis()))
        if (session.replies.size > MAX_REPLIES_PER_SESSION) {
            session.replies.removeAt(0)
        }
        publish()
    }

    /** Sets the one-line result shown under the request. */
    @Synchronized
    fun finish(sessionId: Long, outcome: String) {
        sessions.firstOrNull { it.id == sessionId }?.outcome = outcome
        publish()
    }

    @Synchronized
    fun setPlan(sessionId: Long, plan: List<PlanStep>) {
        sessions.firstOrNull { it.id == sessionId }?.plan = plan
        publish()
    }

    /** Sets the result of the final check. */
    @Synchronized
    fun setChecks(sessionId: Long, checks: List<Check>) {
        sessions.firstOrNull { it.id == sessionId }?.checks = checks
        publish()
    }

    @Synchronized
    fun setRecording(sessionId: Long, name: String) {
        sessions.firstOrNull { it.id == sessionId }?.recording = name
        publish()
    }

    /** Call after the recordings are deleted. */
    @Synchronized
    fun forgetRecordings() {
        sessions.forEach { it.recording = null }
        publish()
    }

    private fun publish() {
        mutableFeed.value = sessions.reversed().map { session ->
            Session(session.id, session.request, session.startedAtMillis, session.replies.toList(), session.outcome, session.plan, session.checks, session.recording)
        }
    }

    @Synchronized
    fun clear() {
        sessions.clear()
        publish()
    }

    private const val MAX_SESSIONS = 20
    private const val MAX_REPLIES_PER_SESSION = 64
    private const val MAX_REQUEST_LENGTH = 1_000
    private const val MAX_REPLY_LENGTH = 12_000
}
