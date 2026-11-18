package com.mirrorflow.receiver.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mirrorflow.design.MirrorFlowTheme
import com.mirrorflow.receiver.Mode
import com.mirrorflow.receiver.ReceiverApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Drives the real receiver screens with D-pad key events, the way a MINIX / Shield remote does
 * (Up/Down/Left/Right/OK), and checks where focus goes.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land")
class TvRemoteNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val hub get() = ApplicationProvider.getApplicationContext<ReceiverApp>().hub

    /** One remote button press, then let the UI settle (recomposition + effects), like real frames between presses. */
    private fun press(key: Key, times: Int = 1) = repeat(times) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle(); rule.mainClock.advanceTimeBy(120); rule.waitForIdle()
    }
    private fun focused(): SemanticsNodeInteraction = rule.onNode(isFocused(), useUnmergedTree = false)
    private fun focusedText(): String = runCatching {
        focused().fetchSemanticsNode().config.toString()
    }.getOrDefault("<nothing focused>")

    // ---------------------------------------------------------------- Bug 2: Settings / Receiver Name

    private fun openSettingsAndFocusName(): String {
        val name = hub.settings.current.receiverName
        rule.mainClock.autoAdvance = false
        rule.setContent { MirrorFlowTheme(dark = true, tenFoot = true) { SettingsScreen(hub, onBack = {}) } }
        rule.mainClock.advanceTimeBy(500)
        // From the Back button, walk down until the Receiver Name field has focus.
        repeat(4) { if (!focusedText().contains(name)) press(Key.DirectionDown) }
        assertTrue("Receiver Name field should be reachable with Down: ${focusedText()}", focusedText().contains(name))
        return name
    }

    @Test fun downMovesPastReceiverName() {
        val name = openSettingsAndFocusName()
        press(Key.DirectionDown)
        val after = focusedText()
        assertFalse("Down must leave the Receiver Name field (focus trapped): $after", after.contains(name))
        assertFalse("Something must have focus after leaving the field", after == "<nothing focused>")
        press(Key.DirectionUp)
        assertTrue("Up must come back to the Receiver Name field: ${focusedText()}", focusedText().contains(name))
    }

    @Test fun rightReachesSaveAndOkActivatesIt() {
        openSettingsAndFocusName()
        press(Key.DirectionRight)
        assertTrue("Right from the name field must reach Save: ${focusedText()}", focusedText().contains("Save"))
        press(Key.Enter) // Save is clickable with OK; must not crash or move focus away
        assertTrue(focusedText().contains("Save"))
    }

    @Test fun okEditsThenDownReturnsToNavigationAndBackCancels() {
        val name = openSettingsAndFocusName()
        press(Key.Enter)                                   // OK = start editing
        rule.mainClock.advanceTimeBy(300); rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).assertExists("OK should open the text field for editing")
        rule.onNode(hasSetTextAction()).performTextReplacement("Living Room TV")
        press(Key.DirectionDown)                           // leave editing, keep text
        rule.mainClock.advanceTimeBy(300)
        assertTrue("After editing, focus returns to the field: ${focusedText()}", focusedText().contains("Living Room TV"))
        press(Key.DirectionDown)
        assertFalse("…and Down then continues through the settings: ${focusedText()}", focusedText().contains("Living Room TV"))
        // Back while editing cancels the edit and restores the saved name.
        press(Key.DirectionUp); press(Key.Enter); rule.mainClock.advanceTimeBy(300); rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextReplacement("Something else")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle(); rule.mainClock.advanceTimeBy(300); rule.waitForIdle()
        assertTrue("Back cancels editing: ${focusedText()}", focusedText().contains("Living Room TV") || focusedText().contains(name))
        rule.onNode(hasText("Something else")).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- Bug 3: mirroring overlay

    private fun openMirror() {
        hub.settings.update { it.copy(aspectMode = 0) }
        rule.mainClock.autoAdvance = false
        rule.setContent { MirrorFlowTheme(dark = true, tenFoot = true) { MirrorScreen(hub, Mode.Mirroring("Galaxy S24 Ultra", "android")) } }
        rule.mainClock.advanceTimeBy(300)
    }

    @Test fun overlayLeftRightMovesAndOkChangesAspect() {
        openMirror()
        assertTrue("Overlay opens with focus on Fit: ${focusedText()}", focusedText().contains("Fit"))
        press(Key.DirectionRight)
        rule.mainClock.advanceTimeBy(500)
        assertTrue("Right must move to Fill and stay there: ${focusedText()}", focusedText().contains("Fill"))
        press(Key.Enter)
        assertEquals("OK on Fill changes the display mode", 1, hub.settings.current.aspectMode)
        press(Key.DirectionRight)
        assertTrue(focusedText().contains("Stretch"))
        press(Key.Enter)
        assertEquals(2, hub.settings.current.aspectMode)
        press(Key.DirectionLeft, 2)
        assertTrue("Left goes back to Fit: ${focusedText()}", focusedText().contains("Fit"))
        press(Key.Enter)
        assertEquals(0, hub.settings.current.aspectMode)
        press(Key.DirectionRight, 3)
        assertTrue("Disconnect is reachable: ${focusedText()}", focusedText().contains("Disconnect"))
    }

    @Test fun backHidesAndShowsOverlayWithoutDisconnecting() {
        openMirror()
        rule.onNode(hasText("Disconnect")).assertExists()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.mainClock.advanceTimeBy(1000)
        rule.onNode(hasText("Disconnect")).assertDoesNotExist()
        // Any key (or Back) brings the overlay back with focus on its first control.
        press(Key.DirectionCenter)
        rule.mainClock.advanceTimeBy(500)
        assertTrue("Overlay reopens with focus: ${focusedText()}", focusedText().contains("Fit"))
    }

    @Test fun overlayAutoHidesAfterInactivityButNotWhileNavigating() {
        openMirror()
        repeat(4) { press(Key.DirectionRight); rule.mainClock.advanceTimeBy(2000); press(Key.DirectionLeft) }
        rule.onNode(hasText("Disconnect")).assertExists() // kept open while the user is pressing keys
        rule.mainClock.advanceTimeBy(7000)
        rule.onNode(hasText("Disconnect")).assertDoesNotExist()
    }
}
