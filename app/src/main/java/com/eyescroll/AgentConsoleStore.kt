package com.eyescroll

/** Keeps a small, in-memory transcript of LLM replies for the Console tab. */
internal object AgentConsoleStore {
    data class Reply(val phase: String, val text: String, val timestampMillis: Long)
    data class Session(val id: Long, val request: String, val startedAtMillis: Long, val replies: List<Reply>)

    private data class MutableSession(
        val id: Long,
        val request: String,
        val startedAtMillis: Long,
        val replies: MutableList<Reply> = mutableListOf()
    )

    private val sessions = ArrayDeque<MutableSession>()
    private var nextId = 1L

    @Synchronized
    fun start(request: String): Long {
        val session = MutableSession(nextId++, request.take(MAX_REQUEST_LENGTH), System.currentTimeMillis())
        sessions.addLast(session)
        while (sessions.size > MAX_SESSIONS) sessions.removeFirst()
        return session.id
    }

    @Synchronized
    fun addReply(sessionId: Long, phase: String, text: String) {
        val session = sessions.firstOrNull { it.id == sessionId } ?: return
        session.replies.add(Reply(phase, text.take(MAX_REPLY_LENGTH), System.currentTimeMillis()))
        if (session.replies.size > MAX_REPLIES_PER_SESSION) {
            session.replies.removeAt(0)
        }
    }

    @Synchronized
    fun snapshot(): List<Session> = sessions.reversed().map { session ->
        Session(session.id, session.request, session.startedAtMillis, session.replies.toList())
    }

    @Synchronized
    fun clear() {
        sessions.clear()
    }

    private const val MAX_SESSIONS = 20
    private const val MAX_REPLIES_PER_SESSION = 64
    private const val MAX_REQUEST_LENGTH = 1_000
    private const val MAX_REPLY_LENGTH = 12_000
}
