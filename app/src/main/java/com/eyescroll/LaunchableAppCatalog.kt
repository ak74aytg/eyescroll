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

    fun grammar(agentName: String): String {
        val commands = mutableListOf(
            "up", "down", "left", "right", "swipe left", "swipe right",
            "tap", "tap center", "tap the center of the screen", "tap the middle of the screen",
            "play", "pause", "stop", "start", "back", "mute", "volume up", "volume down", "close all",
            "next", "previous", "next reel", "next video", "previous reel", "previous video",
            "scroll up", "scroll down", "go up", "go down", "go to next reel", "go to next video",
            "go to previous reel", "go to previous video", "scroll to next reel", "scroll to previous reel",
            "scroll down a bit", "scroll down a little", "scroll up a bit", "scroll up a little"
        )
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

            val candidates = activities.mapNotNull { resolveInfo ->
                val activityInfo = resolveInfo.activityInfo ?: return@mapNotNull null
                if (activityInfo.packageName == ownPackageName) return@mapNotNull null

                val displayName = try {
                    resolveInfo.loadLabel(packageManager)?.toString()?.trim().orEmpty()
                } catch (_: RuntimeException) {
                    ""
                }
                val spokenName = normalize(displayName)
                if (spokenName.isBlank() || spokenName.length > MAX_NAME_LENGTH) return@mapNotNull null

                LaunchableApp(
                    spokenName = spokenName,
                    displayName = displayName,
                    packageName = activityInfo.packageName,
                    activityName = activityInfo.name
                )
            }.distinctBy { "${it.spokenName}:${it.packageName}" }

            // A spoken label that refers to multiple packages cannot be safely resolved.
            val uniqueNames = candidates.groupBy { it.spokenName }
                .filterValues { matches -> matches.map { it.packageName }.distinct().size == 1 }
                .mapValues { (_, matches) -> matches.first() }

            return LaunchableAppCatalog(uniqueNames)
        }

        fun normalize(text: String): String = text
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

        private const val MAX_NAME_LENGTH = 48
    }
}
