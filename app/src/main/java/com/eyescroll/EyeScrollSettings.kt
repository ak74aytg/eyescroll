package com.eyescroll

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Persistent app preferences. The API key is encrypted with an Android Keystore AES key. */
internal object EyeScrollSettings {
    const val COMMAND_SCROLL_UP = "scroll_up"
    const val COMMAND_SCROLL_DOWN = "scroll_down"
    const val COMMAND_SWIPE_LEFT = "swipe_left"
    const val COMMAND_SWIPE_RIGHT = "swipe_right"
    const val COMMAND_TAP = "tap"
    const val COMMAND_PLAY = "play_tap"
    const val COMMAND_PAUSE = "pause_tap"
    const val COMMAND_STOP = "stop_tap"
    const val COMMAND_START = "start_tap"
    const val COMMAND_BACK = "back"
    const val COMMAND_OPEN_APP = "open_app"
    const val COMMAND_CLOSE_APP = "close_app"
    const val COMMAND_CLOSE_ALL = "close_all"
    const val COMMAND_MUTE = "mute"
    const val COMMAND_VOLUME_UP = "volume_up"
    const val COMMAND_VOLUME_DOWN = "volume_down"
    const val COMMAND_SCREEN_INTERACTION = "screen_interaction"
    const val COMMAND_LONG_PRESS = "long_press"
    const val COMMAND_TEXT_INPUT = "text_input"
    const val COMMAND_SCROLL_CONTAINER = "scroll_container"
    const val COMMAND_DRAG = "drag"
    const val COMMAND_SYSTEM_NAVIGATION = "system_navigation"

    val commandOptions = listOf(
        COMMAND_SCROLL_UP to "Scroll up",
        COMMAND_SCROLL_DOWN to "Scroll down",
        COMMAND_SWIPE_LEFT to "Swipe left",
        COMMAND_SWIPE_RIGHT to "Swipe right",
        COMMAND_TAP to "Tap center",
        COMMAND_PLAY to "Play (center tap)",
        COMMAND_PAUSE to "Pause (center tap)",
        COMMAND_STOP to "Stop (center tap)",
        COMMAND_START to "Start (center tap)",
        COMMAND_BACK to "Back",
        COMMAND_OPEN_APP to "Open apps",
        COMMAND_CLOSE_APP to "Close current app",
        COMMAND_CLOSE_ALL to "Close all (Home)",
        COMMAND_MUTE to "Mute ringer",
        COMMAND_VOLUME_UP to "Volume up",
        COMMAND_VOLUME_DOWN to "Volume down",
        COMMAND_SCREEN_INTERACTION to "Tap visible screen items (LLM)",
        COMMAND_LONG_PRESS to "Long press screen items (LLM)",
        COMMAND_TEXT_INPUT to "Enter text into fields (LLM)",
        COMMAND_SCROLL_CONTAINER to "Scroll app containers (LLM)",
        COMMAND_DRAG to "Drag controls (LLM)",
        COMMAND_SYSTEM_NAVIGATION to "Open notifications, quick settings, Recents (LLM)"
    )

    enum class Option(val label: String, val detail: String, val default: Boolean) {
        FLOATING_BOX("Floating voice box", "Shows what I hear, over any app, after the wake phrase.", true),
        HEADSET_MICROPHONE("Listen through Bluetooth headphones", "Hears you away from the phone. While I listen, music plays at phone-call quality.", true),
        PHONE_RECOGNIZER("Use this phone's recognizer", "Android 13+. Offline and more accurate for full sentences.", true),
        QUIET_MEDIA("Pause media while I listen", "Keeps music and videos from drowning out your request.", true),
        EARLY_PLAN("Plan while you finish speaking", "Asks your AI provider at the first short pause, so I can act sooner. Costs an extra AI call when you go on speaking.", true),
        CHECK_RESULT("Double-check results", "Before saying “done”, compares the final screen with what you asked. At most one more AI call, or two if something is missing.", true),
        REVIEW_EVERY_STEP("Review every step", "A second AI call checks each step first, which makes requests slower. When off, only risky steps are reviewed, such as sending, paying or deleting.", false),
        ASK_EVERY_STEP("Ask before every step", "Waits for your OK before each tap, swipe or text entry.", false),
        SPOKEN_REPLIES("Speak replies", "Reads the result of a request aloud.", false),
        RECORD_AI("Record AI calls", "Saves what I heard and everything sent to and received from your AI provider, including text on your screen, as JSON files on this phone. Share or delete them in Activity.", false)
    }

    data class LlmConfig(val endpoint: String, val model: String, val apiKey: String)

    private const val PREFS = "eyescroll_user_settings_v1"
    private const val KEY_AGENT_NAME = "agent_name"
    private const val KEY_VOICE_MODEL = "voice_model"
    private const val KEY_LLM_ENABLED = "llm_enabled"
    private const val KEY_LLM_ENDPOINT = "llm_endpoint"
    private const val KEY_LLM_MODEL = "llm_model"
    private const val KEY_LLM_KEY = "llm_api_key_encrypted"
    private const val KEYSTORE_ALIAS = "eyescroll_llm_api_key"
    private const val DEFAULT_AGENT_NAME = "Bobby"

    fun agentName(context: Context): String = prefs(context).getString(KEY_AGENT_NAME, DEFAULT_AGENT_NAME) ?: DEFAULT_AGENT_NAME

    fun saveAgentName(context: Context, value: String): Boolean {
        val normalized = LaunchableAppCatalog.normalize(value)
        if (normalized.isBlank() || normalized.length > 24 || normalized.any { !it.isLetterOrDigit() && it != ' ' }) return false
        prefs(context).edit().putString(KEY_AGENT_NAME, normalized).apply()
        return true
    }

    fun isCommandEnabled(context: Context, command: String): Boolean =
        prefs(context).getBoolean("command_$command", true)

    fun setCommandEnabled(context: Context, command: String, enabled: Boolean) {
        prefs(context).edit().putBoolean("command_$command", enabled).apply()
    }

    fun isLlmEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_LLM_ENABLED, false)

    fun setLlmEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LLM_ENABLED, enabled).apply()
    }

    fun voiceModel(context: Context): VoiceModel =
        prefs(context).getString(KEY_VOICE_MODEL, null)
            ?.let { saved -> VoiceModel.entries.firstOrNull { it.name == saved } } ?: VoiceModel.COMPACT

    fun setVoiceModel(context: Context, model: VoiceModel) {
        prefs(context).edit().putString(KEY_VOICE_MODEL, model.name).apply()
    }

    fun isOptionEnabled(context: Context, option: Option): Boolean =
        prefs(context).getBoolean("option_${option.name.lowercase()}", option.default)

    fun setOptionEnabled(context: Context, option: Option, enabled: Boolean) {
        prefs(context).edit().putBoolean("option_${option.name.lowercase()}", enabled).apply()
    }

    fun llmConfig(context: Context): LlmConfig {
        val p = prefs(context)
        return LlmConfig(
            endpoint = p.getString(KEY_LLM_ENDPOINT, "").orEmpty(),
            model = p.getString(KEY_LLM_MODEL, "").orEmpty(),
            apiKey = decryptApiKey(p.getString(KEY_LLM_KEY, "").orEmpty())
        )
    }

    fun hasSavedApiKey(context: Context): Boolean = llmConfig(context).apiKey.isNotBlank()

    fun clearApiKey(context: Context) {
        prefs(context).edit().remove(KEY_LLM_KEY).apply()
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEYSTORE_ALIAS)
        } catch (_: Exception) {
            // The encrypted value is already removed from app preferences.
        }
    }

    @Synchronized
    fun saveLlmConfig(context: Context, endpoint: String, model: String, apiKey: String): Boolean {
        val encryptedKey = if (apiKey.isBlank()) null else encryptApiKey(apiKey.trim()) ?: return false
        prefs(context).edit()
            .putString(KEY_LLM_ENDPOINT, endpoint.trim())
            .putString(KEY_LLM_MODEL, model.trim())
            .apply {
                if (encryptedKey != null) putString(KEY_LLM_KEY, encryptedKey)
            }.apply()
        return true
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    private fun encryptApiKey(value: String): String? {
        if (value.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun decryptApiKey(encoded: String): String {
        if (encoded.isBlank()) return ""
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            val ivSize = 12
            require(combined.size > ivSize)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, combined.copyOfRange(0, ivSize)))
            String(cipher.doFinal(combined.copyOfRange(ivSize, combined.size)), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
