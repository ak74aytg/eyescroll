package com.eyescroll

import android.content.Intent
import android.content.pm.PackageManager
import org.json.JSONArray
import java.util.Locale

/** Provides the installed launcher names that can be included in Vosk's command grammar. */
internal class LaunchableAppCatalog private constructor(
    val appsBySpokenName: Map<String, LaunchableApp>
) {
    data class LaunchableApp(
        val spokenName: String,
        val displayName: String,
        val packageName: String,
        val activityName: String
    ) {
        fun launchIntent(): Intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(packageName, activityName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun grammar(agentName: String, includeDialog: Boolean): String {
        val commands = CommandMatcher.SIMPLE_COMMANDS.toMutableList()
        if (includeDialog) commands += CommandMatcher.DIALOG_COMMANDS
        appsBySpokenName.keys.forEach {
            commands.add("open $it")
            commands.add("close $it")
        }

        val normalizedAgentName = normalize(agentName)
        val wakePhrase = "hey $normalizedAgentName"
        val pausePhrase = "bye $normalizedAgentName"
        return JSONArray().apply {
            commands.forEach { put(it) }
            put(wakePhrase)
            put(pausePhrase)
            commands.forEach { put("$wakePhrase $it") }
            put("[unk]")
        }.toString()
    }

    companion object {
        fun load(packageManager: PackageManager, ownPackageName: String): LaunchableAppCatalog {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val activities = packageManager.queryIntentActivities(launcherIntent, 0)

            val candidates = activities.flatMap { resolveInfo ->
                val activityInfo = resolveInfo.activityInfo ?: return@flatMap emptyList()
                if (activityInfo.packageName == ownPackageName) return@flatMap emptyList()

                val displayName = try {
                    resolveInfo.loadLabel(packageManager)?.toString()?.trim().orEmpty()
                } catch (_: RuntimeException) {
                    ""
                }
                spokenNames(displayName).map { spokenName ->
                    LaunchableApp(
                        spokenName = spokenName,
                        displayName = displayName,
                        packageName = activityInfo.packageName,
                        activityName = activityInfo.name
                    )
                }
            }.distinctBy { "${it.spokenName}:${it.packageName}" }

            // A spoken label that refers to multiple packages cannot be safely resolved.
            val uniqueNames = candidates.groupBy { it.spokenName }
                .filterValues { matches -> matches.map { it.packageName }.distinct().size == 1 }
                .mapValues { (_, matches) -> matches.first() }

            return LaunchableAppCatalog(uniqueNames)
        }

        /**
         * The label plus a form split at capitals and digits: "YouTube" is also "you tube". Vosk skips grammar words
         * missing from its dictionary, so brand names often match only in split form.
         */
        fun spokenNames(displayName: String): List<String> {
            val split = displayName
                .replace(Regex("(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})"), " ")
            return listOf(normalize(displayName), normalize(split)).distinct()
                .filter { it.isNotBlank() && it.length <= MAX_NAME_LENGTH }
        }

        fun normalize(text: String): String = text
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

        private const val MAX_NAME_LENGTH = 48
    }
}
