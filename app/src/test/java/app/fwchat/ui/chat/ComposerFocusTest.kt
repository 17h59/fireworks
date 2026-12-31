package app.fwchat.ui.chat

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.fwchat.domain.Role
import app.fwchat.ui.shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Ce que le systeme annonce quand le clavier s'ouvre ou se ferme. */
internal fun Activity.keyboard(open: Boolean) {
    val insets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (open) 500 else 0))
        .setVisible(WindowInsetsCompat.Type.ime(), open)
        .build()
    ViewCompat.dispatchApplyWindowInsets(window.decorView, insets)
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ComposerFocusTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var draft by mutableStateOf("")
    private var generating by mutableStateOf(false)
    private var web by mutableStateOf(false)
    private var buttons by mutableStateOf(true)
    private var dark by mutableStateOf(false)

    private val field get() = rule.onNode(hasSetTextAction())
    private val globe get() = rule.onNodeWithContentDescription("Recherche web")
    private val picture get() = rule.onNodeWithContentDescription("Ajouter des images")
    private fun SemanticsNodeInteraction.width() = getUnclippedBoundsInRoot().width
    private fun keyboard(open: Boolean) {
        rule.runOnUiThread { rule.activity.keyboard(open) }
        rule.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun Content() = ChatFixture(
        ChatUiState("c", false, loaded = true, thread = uiThread(uiMessage("u", Role.USER, "Bonjour"), uiMessage("a", Role.ASSISTANT, "Bonsoir."))), dark,
    ) {
        Composer(
            draft, { draft = it }, generating, draft.isNotBlank(), {}, {},
            imageActions = if (buttons) ImageActions({}, {}) else null, webSearch = web, onWebSearch = if (buttons) { { web = it } } else null,
        )
    }

    @Test
    fun theButtonsLeaveTheirPlaceWhileWritingAndComeBackWithTheKeyboardClosed() {
        rule.setContent { Content() }
        val narrow = field.width()
        val height = field.getUnclippedBoundsInRoot().height
        rule.shot("saisie-repos")
        field.performClick()
        field.assertIsFocused()
        keyboard(true)
        globe.assertDoesNotExist()
        picture.assertDoesNotExist()
        field.assertIsFocused()
        assertEquals("champ + bouton d'envoi, rien d'autre", (360 - 12 - 12 - 52 - 8).toFloat(), field.width().value, 0.6f)
        assertTrue(field.width() > narrow + 90.dp)
        assertEquals(height, field.getUnclippedBoundsInRoot().height)
        field.performTextInput("Un debut de phrase")
        generating = true
        rule.waitForIdle()
        globe.assertDoesNotExist()
        field.assertIsFocused()
        rule.shot("saisie-active")

        keyboard(false)
        rule.mainClock.advanceTimeBy(500)
        field.assertIsNotFocused()
        field.assertTextContains("Un debut de phrase")
        globe.assertExists()
        picture.assertExists()
        assertEquals(narrow.value, field.width().value, 0.6f)
    }

    @Test
    fun theEmptyFieldRemindsThatTheWebIsOn() {
        web = true
        rule.setContent { Content() }
        rule.onNodeWithText("Message…").assertExists()
        field.performClick()
        rule.onNodeWithText("Message… (web activé)").assertExists()
        dark = true
        rule.shot("saisie-web", dark = true)
    }

    @Test
    fun aPhysicalKeyboardOrABlinkKeepsTheFocus() {
        rule.setContent { Content() }
        field.performClick()
        rule.mainClock.advanceTimeBy(1000)
        field.assertIsFocused() // clavier jamais vu
        keyboard(true)
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { rule.activity.keyboard(false) }
        rule.mainClock.advanceTimeBy(50)
        rule.runOnUiThread { rule.activity.keyboard(true) }
        rule.mainClock.advanceTimeBy(500)
        rule.mainClock.autoAdvance = true
        field.assertIsFocused()
    }

    @Test
    fun aRotationKeepsTheDraftAndTheRightLayout() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Content() }
        field.performClick()
        field.performTextInput("Un debut")
        globe.assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        field.assertTextContains("Un debut")
        val focused = runCatching { field.assertIsFocused() }.isSuccess
        if (focused) globe.assertDoesNotExist() else globe.assertExists()
    }

    @Test
    fun withoutButtonsThereIsNoEmptySpace() {
        buttons = false
        rule.setContent { Content() }
        assertEquals((360 - 12 - 12 - 52 - 8).toFloat(), field.width().value, 0.6f)
    }
}
