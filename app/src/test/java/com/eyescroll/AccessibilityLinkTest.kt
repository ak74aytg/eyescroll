package com.eyescroll

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilityLinkTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val ours = ComponentName(app, ScrollAccessibilityService::class.java)
    private val other = "com.google.talkback/com.google.TalkBackService"
    private var saved: String
        get() = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        set(value) { Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value) }

    @Test fun `edits only its own entry in either spelling`() {
        val long = ours.flattenToString()
        val short = ours.flattenToShortString()
        assertTrue(AccessibilityLink.contains("$other:$short", ours))
        assertEquals(other, AccessibilityLink.without("$short:$other:$long", ours))
        assertEquals("$other:$long", AccessibilityLink.with("$other:$short", ours))
        assertEquals(long, AccessibilityLink.with("", ours))
        assertFalse(AccessibilityLink.contains("", ours))
    }

    @Test fun `repair restores the service and leaves others on`() {
        saved = "${ours.flattenToString()}:$other"
        Settings.Secure.putInt(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        runBlocking { AccessibilityLink.toggle(app) }
        assertEquals("$other:${ours.flattenToString()}", saved)
        assertEquals(1, Settings.Secure.getInt(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED))
    }

    @Test fun `counts as on after a repair was cut short, but not after the user switched it off`() {
        saved = other
        assertFalse(AccessibilityLink.isEnabled(app))
        AccessibilityLink.heal(app)
        assertFalse(AccessibilityLink.reconnecting.value)
        app.getSharedPreferences("eyescroll_accessibility_link", Context.MODE_PRIVATE).edit().putBoolean("repairing", true).commit()
        assertTrue(AccessibilityLink.isEnabled(app))
    }

    @Test fun `repair needs the grant`() {
        assertFalse(AccessibilityLink.canRepair(app))
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        assertTrue(AccessibilityLink.canRepair(app))
    }

    @Test fun `asks for Autostart on Xiaomi phones only, and opens its screen`() {
        ShadowBuild.setManufacturer("Google"); ShadowBuild.setBrand("google")
        assertFalse(AccessibilityLink.needsAutostart(app))
        ShadowBuild.setManufacturer("Xiaomi"); ShadowBuild.setBrand("POCO")
        AccessibilityLink.autostartAllowed(app)
        AccessibilityLink.openAutostart(Robolectric.buildActivity(Activity::class.java).get())
        assertEquals("com.miui.securitycenter", shadowOf(app).nextStartedActivity.component!!.packageName)
    }
}
