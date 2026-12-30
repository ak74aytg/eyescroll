package com.eyescroll

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

/**
 * Keeps the accessibility service connected.
 *
 * When a phone kills this app, Android lists the service as crashed and binds it again only by restarting the app.
 * Xiaomi's HyperOS refuses that restart unless Autostart is allowed. The setting then still says "on" while nothing is
 * connected, until the service is switched off and on again.
 */
internal object AccessibilityLink {
    private const val TAG = "EyeScrollLink"
    private const val PREFS = "eyescroll_accessibility_link"
    private const val KEY_REPAIRING = "repairing"
    private const val KEY_AUTOSTART_VISITED = "autostart_visited"
    /** Android usually binds the service within a second of the app starting. */
    private const val GRACE_MS = 4_000L
    /** Android must notice that the service is off before it is switched on again. */
    private const val OFF_MS = 2_000L
    /** Xiaomi's own app operation behind the Autostart switch. */
    private const val OP_XIAOMI_AUTOSTART = 10008

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val mutableReconnecting = MutableStateFlow(false)
    val reconnecting: StateFlow<Boolean> = mutableReconnecting.asStateFlow()

    val isXiaomi: Boolean
        get() = listOf(Build.MANUFACTURER, Build.BRAND).any { it.lowercase() in setOf("xiaomi", "redmi", "poco") }

    /** True when the user has switched the service on, whether or not it is connected. */
    fun isEnabled(context: Context): Boolean =
        contains(enabledServices(context), component(context)) || prefs(context).getBoolean(KEY_REPAIRING, false)

    /** Needs a one-time grant from a computer. No app can get this permission by asking the user on screen. */
    fun canRepair(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun grantCommand(context: Context) = "adb shell pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    /** Waits for Android to connect an enabled service, then switches it off and on if that is allowed. */
    fun heal(context: Context) {
        val app = context.applicationContext
        if (ScrollAccessibilityService.isConnected() || !isEnabled(app) || !lock.tryLock()) return
        mutableReconnecting.value = true
        scope.launch {
            try {
                if (!connects(GRACE_MS) && isEnabled(app) && canRepair(app)) {
                    toggle(app)
                    Log.i(TAG, "Repair finished; connected=${connects(GRACE_MS)}")
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Could not repair the accessibility connection", error)
            } finally {
                mutableReconnecting.value = false
                lock.unlock()
            }
        }
    }

    private suspend fun connects(withinMs: Long): Boolean =
        withTimeoutOrNull(withinMs) { ScrollAccessibilityService.connected.first { it } } != null

    /** Only this app's entry changes, so other accessibility services keep running. */
    suspend fun toggle(context: Context) {
        val component = component(context)
        // If the app dies half way, the next start must still switch the service back on.
        prefs(context).edit().putBoolean(KEY_REPAIRING, true).commit()
        write(context, without(enabledServices(context), component))
        delay(OFF_MS)
        write(context, with(enabledServices(context), component))
        // HyperOS also clears the main switch when it drops a service.
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        prefs(context).edit().putBoolean(KEY_REPAIRING, false).commit()
    }

    private fun write(context: Context, services: String) =
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services)

    private fun enabledServices(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()

    private fun component(context: Context) = ComponentName(context, ScrollAccessibilityService::class.java)

    fun contains(services: String, component: ComponentName) =
        services.split(':').any { ComponentName.unflattenFromString(it) == component }

    fun without(services: String, component: ComponentName) =
        services.split(':').filter { it.isNotBlank() && ComponentName.unflattenFromString(it) != component }.joinToString(":")

    fun with(services: String, component: ComponentName) =
        listOf(without(services, component), component.flattenToString()).filter { it.isNotBlank() }.joinToString(":")

    /** Whether Xiaomi lets the app restart in the background. Null when this phone does not say. */
    fun autostartAllowed(context: Context): Boolean? {
        if (!isXiaomi) return null
        return try {
            // Xiaomi has no public API for this. The method is Android's own, the operation number is Xiaomi's.
            val check = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java
            )
            val mode = check.invoke(
                context.getSystemService(AppOpsManager::class.java), OP_XIAOMI_AUTOSTART, Process.myUid(), context.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (error: Exception) {
            Log.i(TAG, "This phone does not report its Autostart setting", error)
            null
        }
    }

    /** True when the user should be sent to the Autostart screen. If the phone does not report it, once is enough. */
    fun needsAutostart(context: Context): Boolean =
        isXiaomi && !(autostartAllowed(context) ?: prefs(context).getBoolean(KEY_AUTOSTART_VISITED, false))

    /** Opens Xiaomi's Autostart list, or this app's info page when there is none. */
    fun openAutostart(context: Context) {
        prefs(context).edit().putBoolean(KEY_AUTOSTART_VISITED, true).apply()
        val screens = listOf(
            Intent().setComponent(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            ),
            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT)
        )
        for (screen in screens) {
            try {
                context.startActivity(screen)
                return
            } catch (error: RuntimeException) {
                Log.i(TAG, "No Autostart screen at $screen", error)
            }
        }
        openAppInfo(context)
    }

    fun openAppInfo(context: Context) = context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    )

    /** Why Android says the app last stopped, to tell a crash from the phone closing it. */
    fun lastShutdown(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val exit = try {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
        } catch (error: RuntimeException) {
            null
        } ?: return null
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(exit.timestamp))
        return "$time · ${shutdownReason(exit.reason)} (code ${exit.reason})"
    }

    fun shutdownReason(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE ->
            "EyeScroll crashed"
        ApplicationExitInfo.REASON_ANR -> "EyeScroll stopped responding"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone needed memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "the phone found it used too much battery or memory"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "it was closed or force-stopped"
        ApplicationExitInfo.REASON_SIGNALED -> "the phone closed it"
        ApplicationExitInfo.REASON_EXIT_SELF -> "it closed itself"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission changed"
        else -> "closed by the system"
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
