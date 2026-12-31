package app.fwchat.ui.chat

import android.content.ClipboardManager
import android.text.Selection
import android.text.Spannable
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.fwchat.domain.Role
import app.fwchat.ui.markdown.LocalSelectText
import app.fwchat.ui.markdown.SelectionRequest
import app.fwchat.ui.shot
import app.fwchat.ui.theme.FwChatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", shadows = [NoMagnifier::class])
class SelectionUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun onlyTheMenuOpensTheFullView() {
        val requests = mutableListOf<SelectionRequest>()
        val answer = "Premier paragraphe.\n\n- Tomas"
        rule.setContent {
            CompositionLocalProvider(LocalSelectText provides { requests += it }) {
                ChatFixture(ChatUiState("c", false, loaded = true, thread = uiThread(uiMessage("a", Role.ASSISTANT, answer))), false)
            }
        }
        rule.onNodeWithText("Premier paragraphe.").performTouchInput { longClick(Offset(5f, centerY)) }
        assertTrue(requests.isEmpty())
        rule.onNodeWithContentDescription("Plus d'actions sur le message").performClick()
        rule.onNodeWithText("Sélectionner le texte").performClick()
        assertEquals("Premier paragraphe.\n\n• Tomas", requests.single().build().text)
    }

    // ------------------------------------------------------------------ vue de selection

    private fun textView(root: android.view.View): SelectionTextView? = when (root) {
        is SelectionTextView -> root
        is android.view.ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { textView(root.getChildAt(it)) }
        else -> null
    }

    private fun show(request: SelectionRequest, dark: () -> Boolean = { false }, copy: (String) -> Boolean = { true }): SelectionTextView {
        rule.setContent { FwChatTheme(darkTheme = dark()) { SelectionScreen(request, copy, {}) } }
        rule.waitUntil(20_000) { textView(rule.activity.window.decorView)?.text?.isNotEmpty() == true }
        rule.waitForIdle()
        return textView(rule.activity.window.decorView)!!
    }

    @Test
    fun theSelectionCrossesParagraphsAndCopiesPlainText() {
        val md = (1..60).joinToString("\n\n") { "Le paragraphe **numero** $it raconte Mira$it." }
        val copied = mutableListOf<String>()
        val view = show(SelectionRequest.markdown(md), copy = { copied += it; true })
        rule.runOnUiThread {
            val text = view.text as Spannable
            Selection.setSelection(text, text.indexOf("Mira3."), text.indexOf("Le paragraphe numero 5"))
            assertTrue(view.onTextContextMenuItem(android.R.id.copy))
        }
        val clip = rule.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
        assertEquals("Mira3.\n\nLe paragraphe numero 4 raconte Mira4.\n\n", clip.toString())
        val spans = (clip as? android.text.Spanned)?.getSpans(0, clip.length, android.text.ParcelableSpan::class.java).orEmpty()
        assertEquals("rien que du texte dans le presse-papiers", 0, spans.size)
        rule.onNodeWithText("Tout copier").performClick()
        assertTrue(copied.single().startsWith("Le paragraphe numero 1") && copied.single().endsWith("Mira60."))
    }

    @Test
    fun everyStyleIsDrawn() {
        val md = "# La veillée\n\nMira **monte** les marches, un *carnet* à la main. Elle a noté `4-1-7`.\n\n- Tomas attend\n- Le vent se lève\n\n" +
            "> « Ne l'éteins jamais. »\n\n| Nuit | Vent |\n|---|---|\n| 1 | Ouest |\n\n```kotlin\nval lampe = true\nprintln(lampe)\n```\n\nPuis le silence."
        show(SelectionRequest.markdown(md), { true })
        rule.shot("selection-styles", dark = true)
    }

    @Test
    fun aHugeTextOpens() {
        val md = (1..5000).joinToString("\n\n") { "Paragraphe $it avec du **gras** et quelques mots de plus pour remplir." }
        assertTrue(md.length > 300_000)
        val view = show(SelectionRequest.markdown(md))
        assertTrue("4321" in view.text)
        rule.waitUntil(20_000) { view.layout != null && view.layout.lineCount >= 9_999 }
    }
}
