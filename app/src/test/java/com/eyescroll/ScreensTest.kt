package com.eyescroll

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.eyescroll.Assistant.Phase
import com.eyescroll.Assistant.State
import com.eyescroll.ui.ActivityScreen
import com.eyescroll.ui.EyeScrollTheme
import com.eyescroll.ui.HomeScreen
import com.eyescroll.ui.SettingsActions
import com.eyescroll.ui.SettingsScreen
import com.eyescroll.ui.Setup
import com.eyescroll.ui.VoiceBox
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import java.io.File

/** Draws the real screens and saves pictures of them to app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
class ScreensTest {
    @get:Rule val compose = createComposeRule()
    private val level = mutableFloatStateOf(0.7f)

    private fun draw(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            EyeScrollTheme(dark) { Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() } }
        }
        save(name)
    }

    private fun save(name: String) {
        compose.mainClock.advanceTimeBy(1_500)
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        compose.runOnUiThread {
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(picture))
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Composable
    private fun Home(state: State, setup: Setup = Setup(true, true, true, true, true), llm: Boolean = true) = Box(Modifier.padding(top = 32.dp)) {
        HomeScreen(state, level, "Bobby", llm, setup, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }

    @Test fun homeFirstRun() = draw("home-setup") { Home(State(), Setup(false, false, false, true, true), llm = false) }
    @Test fun homeDisconnected() = draw("home-disconnected") { Home(State(), Setup(true, false, true, true, false)) }
    @Test fun homeReconnecting() {
        draw("home-reconnecting", dark = true) { Home(State(), Setup(true, false, true, true, true, reconnecting = true)) }
        compose.onNodeWithText("Set up").assertIsNotEnabled()
    }
    @Test fun homeSleeping() = draw("home-sleeping") { Home(State(Phase.SLEEPING, headset = "WH-1000XM4")) }
    @Test fun homeListeningDark() = draw("home-listening-dark", dark = true) {
        Home(State(Phase.LISTENING, heard = "open instagram and like the first post"))
    }

    @Test fun activity() = draw("activity") {
        val replies = listOf(AgentConsoleStore.Reply("Planner", "{\"done\":true}", 0))
        ActivityScreen(
            listOf(
                AgentConsoleStore.Session(
                    3, "message Priya that I'm late", 0, replies, "I couldn't confirm: The message was sent to Priya",
                    listOf(PlanStep("Open the chat with Priya", PlanStep.State.DONE), PlanStep("Send the message", PlanStep.State.ACTIVE)),
                    listOf(
                        Check("The chat with Priya is open", Check.Status.SATISFIED, ""),
                        Check("The message was sent to Priya", Check.Status.UNMET, "The text is still in the input field")
                    )
                ),
                AgentConsoleStore.Session(2, "open instagram and like the first post", 0, replies, "Liked the first post", recording = "eyescroll-1.json"),
                AgentConsoleStore.Session(1, "scroll down", 0, emptyList(), "Scrolled down")
            ), 2, {}, {}, {}, PaddingValues(top = 32.dp)
        )
    }

    @Test fun stayingConnected() {
        ShadowBuild.setManufacturer("Xiaomi")
        draw("settings-connection") {
            Box(Modifier.verticalScroll(rememberScrollState())) { SettingsScreen("Bobby", true, false, {}, SettingsActions({}, {}, {}, {}, {}, {})) }
        }
        // Scrolling never finishes while the clock stands still.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Staying connected").performScrollTo().performClick()
        compose.onNodeWithText("Copy command").performScrollTo()
        save("settings-connection")
        compose.onNodeWithText("Copy command").assertIsDisplayed()
    }

    @Test fun settings() = draw("settings") {
        Box(Modifier.padding(top = 32.dp)) { SettingsScreen("Bobby", true, false, {}, SettingsActions({}, {}, {}, {}, {}, {})) }
    }

    @Composable
    private fun BoxFor(state: State, editing: Boolean = false, onSubmit: (String) -> Unit = {}, onAnswer: (Boolean) -> Unit = {}) =
        VoiceBox(state, level, true, editing, {}, onSubmit, {}, onAnswer)

    private val plan = listOf(
        PlanStep("Open Instagram", PlanStep.State.DONE),
        PlanStep("Open the chat with Priya", PlanStep.State.ACTIVE),
        PlanStep("Send the message", PlanStep.State.TODO)
    )

    @Test fun voiceBoxStates() = draw("voice-box") {
        Column(Modifier.background(Color(0xFF8899AA)).padding(top = 32.dp)) {
            BoxFor(State(Phase.LISTENING, message = "I'm listening"))
            BoxFor(State(Phase.LISTENING, heard = "open instagram and message", message = "I'm listening"))
            BoxFor(State(Phase.WORKING, heard = "open instagram and message Priya that I'm running late", heardIsFinal = true, message = "Opening the chat", step = 3, plan = plan))
            BoxFor(State(Phase.CONFIRMING, heard = "message Priya I'm late", heardIsFinal = true, message = "Tapping Send\nThis sends a message", step = 4))
            BoxFor(State(Phase.PROBLEM, heard = "turn on the oven", heardIsFinal = true, message = "I can't find a way to do that"))
        }
    }

    @Test fun questionAnswers() {
        var answer: Boolean? = null
        draw("voice-box-question") { BoxFor(State(Phase.CONFIRMING, heard = "send it", message = "Tapping Send"), onAnswer = { answer = it }) }
        compose.onNodeWithText("Allow").assertIsDisplayed().performClick()
        assertEquals(true, answer)
    }

    @Test fun correctedTextIsSubmitted() {
        var sent = ""
        draw("voice-box-editing") { BoxFor(State(Phase.LISTENING, heard = "deepen intern gram"), editing = true, onSubmit = { sent = it }) }
        compose.onNodeWithContentDescription("Your request").performTextReplacement("open instagram")
        save("voice-box-editing")
        compose.onNodeWithContentDescription("Send").performClick()
        assertEquals("open instagram", sent)
    }
}
