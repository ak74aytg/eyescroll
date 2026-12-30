package com.eyescroll

import android.os.Looper
import android.view.WindowManager
import com.eyescroll.Assistant.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppStartTest {
    @Test fun `app opens and closes`() {
        Robolectric.buildActivity(MainActivity::class.java).setup().pause().stop().destroy()
        Robolectric.buildActivity(PrivacyPolicyActivity::class.java).setup().destroy()
    }

    @Test fun `voice box window follows the assistant and never takes focus`() {
        val service = Robolectric.buildService(ScrollAccessibilityService::class.java).create().get()
        val box = FloatingVoiceBox(service)
        val windows = shadowOf(service.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl
        box.attach()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(box.isShowing)

        Assistant.update { it.copy(phase = Phase.LISTENING, message = "I'm listening", floating = true) }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(box.isShowing)
        val layout = windows.views.single().layoutParams as WindowManager.LayoutParams
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, layout.type)
        assertTrue(layout.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        box.setTouchable(false)

        Assistant.update { Assistant.State() }
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertFalse(box.isShowing)
        box.detach()
    }

    @Test fun `voice service starts and stops cleanly`() {
        val service = Robolectric.buildService(VoiceScrollService::class.java).create()
        service.get().submit("ignored until the recognizer is ready")
        service.destroy()
        assertEquals(Phase.OFF, Assistant.state.value.phase)
    }
}
