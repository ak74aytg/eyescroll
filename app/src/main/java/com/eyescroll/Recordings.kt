package com.eyescroll

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything about one AI request, for finding out later why it was slow or wrong: what each recognizer heard, every
 * message to and from the provider with its duration, and what each step changed. Holds no audio, picture or API key.
 */
internal class RequestRecording(
    private val request: String, private val heard: Heard?, private val config: EyeScrollSettings.LlmConfig,
    private val startedAtMillis: Long = System.currentTimeMillis()
) {
    private val prompts = JSONObject()
    private val timeline = JSONArray()
    private var plan: List<PlanStep> = emptyList()
    private var checks: List<Check> = emptyList()

    @Synchronized fun add(call: LlmCommandAgent.Call) {
        // The instructions are long and the same for every call of a phase, so they are kept once.
        prompts.put(call.phase, call.system)
        timeline.put(
            JSONObject().put("at_ms", call.startedAtMillis - startedAtMillis).put("kind", "ai_call").put("phase", call.phase)
                .put("duration_ms", call.durationMs)
                .put("sent", try { JSONObject(call.input) } catch (_: JSONException) { call.input })
                .put(if (call.error == null) "received" else "error", call.error ?: call.response)
        )
    }

    @Synchronized fun add(event: String, text: String) {
        timeline.put(
            JSONObject().put("at_ms", System.currentTimeMillis() - startedAtMillis).put("kind", "event").put("phase", event).put("text", text)
        )
    }

    @Synchronized fun setPlan(value: List<PlanStep>) { plan = value }
    @Synchronized fun setChecks(value: List<Check>) { checks = value }

    @Synchronized fun toJson(outcome: String, success: Boolean?): String {
        val calls = (0 until timeline.length()).map { timeline.getJSONObject(it) }.filter { it.getString("kind") == "ai_call" }
        val json = JSONObject()
            .put("format", "eyescroll-recording-1")
            .put("started_at", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(startedAtMillis)))
            .put("phone", "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
            .put("provider", Uri.parse(config.endpoint).host.orEmpty()).put("model", config.model)
            .put("request", request)
            .put("outcome", outcome).put("success", success ?: JSONObject.NULL)
            .put("duration_ms", System.currentTimeMillis() - startedAtMillis)
            .put("ai_calls", calls.size).put("ai_ms", calls.sumOf { it.getLong("duration_ms") })
            .put("plan", JSONArray(plan.map { "${it.state.name.lowercase()}: ${it.goal}" }))
            .put("checks", JSONArray(checks.map { "${it.status.name.lowercase()}: ${it.requirement}. ${it.reason}" }))
            .put("timeline", timeline)
            .put("prompts", prompts)
        if (heard != null) json.put(
            "heard", JSONObject().put("readings", JSONArray(heard.transcripts)).put("shown_while_speaking", heard.live)
                .put("phone_final", JSONArray(heard.finals)).put("vosk", heard.fallback).put("phone_log", JSONArray(heard.log))
        )
        val text = json.toString(2)
        // Providers sometimes quote the key in an error message.
        return if (config.apiKey.isBlank()) text else text.replace(config.apiKey, "[API key]")
    }
}

/** The recordings saved in app-private storage. The user turns them on, shares them and deletes them. */
internal object Recordings {
    private val mutableCount = MutableStateFlow(0)
    val count: StateFlow<Int> = mutableCount.asStateFlow()

    private fun directory(context: Context) = File(context.filesDir, "ai-recordings")
    fun files(context: Context): List<File> =
        directory(context).listFiles { file -> file.extension == "json" }.orEmpty().sortedByDescending { it.name }

    fun refresh(context: Context) { mutableCount.value = files(context).size }

    /** Returns the file name. */
    @Synchronized
    fun save(context: Context, json: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val file = File(directory(context).apply { mkdirs() }, "eyescroll-$stamp.json")
        file.writeText(json)
        files(context).drop(MAX_FILES).forEach { it.delete() }
        refresh(context)
        return file.name
    }

    @Synchronized
    fun deleteAll(context: Context) {
        files(context).forEach { it.delete() }
        refresh(context)
    }

    /** Lets the user send the named recording, or all of them, with any app. Null when there is none. */
    fun shareIntent(context: Context, name: String?): Intent? {
        val chosen = files(context).filter { name == null || it.name == name }
        if (chosen.isEmpty()) return null
        val uris = chosen.map { FileProvider.getUriForFile(context, "${context.packageName}.recordings", it) }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        send.type = "application/json"
        send.clipData = ClipData.newRawUri("EyeScroll recordings", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, if (uris.size == 1) "Share recording" else "Share ${uris.size} recordings")
    }

    private const val MAX_FILES = 50
}
