package app.fwchat.ui.chat

import android.content.ClipboardManager
import android.content.Context
import android.text.Selection
import android.text.Spannable
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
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
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class SelectionUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val requests = mutableListOf<SelectionRequest>()
    private val opened = mutableListOf<String>()

    private fun pressed(): String {
        val built = requests.last().build()
        val from = built.offset ?: return "(rien)"
        return built.doc.text.substring(from).takeWhile { it.isLetterOrDigit() || it == '_' }
    }

    private fun chat(ui: ChatUiState, live: Map<String, StreamingText> = emptyMap()) = rule.setContent {
        CompositionLocalProvider(
            LocalSelectText provides { requests += it },
            LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } },
        ) { ChatFixture(ui, false, streaming = remember { mutableStateOf(live) }) }
    }

    private val answer = "Premier paragraphe court.\n\nDeuxième paragraphe avec un [lien](https://a.fr) dedans.\n\n- Tomas\n\n```\nval code = 1\n```"

    @Test
    fun aLongPressOpensTheWholeMessageAtThatPlace() {
        chat(ChatUiState("c", false, loaded = true, thread = uiThread(uiMessage("u", Role.USER, "Bonjour Mira"), uiMessage("a", Role.ASSISTANT, answer))))
        rule.onNodeWithText("Premier paragraphe court.").performTouchInput { longClick(Offset(5f, centerY)) }
        assertEquals("Premier", pressed())
        assertTrue("message entier", "Tomas" in requests.last().build().doc.text && "val code = 1" in requests.last().build().doc.text)
        rule.onNodeWithText("Tomas").performTouchInput { longClick(center) }
        assertTrue(pressed(), pressed().let { it.length >= 2 && "Tomas".endsWith(it) })
        rule.onNodeWithText("val code = 1").performTouchInput { longClick(Offset(3f, centerY)) }
        assertEquals("val", pressed())
        rule.onNodeWithText("Bonjour Mira").performTouchInput { longClick(Offset(3f, centerY)) }
        assertEquals("Bonjour", pressed())
        assertEquals("Bonjour Mira", requests.last().build().doc.text)
    }

    @Test
    fun tapsScrollsAndLinksKeepTheirGestures() {
        chat(ChatUiState("c", false, loaded = true, thread = uiThread(uiMessage("a", Role.ASSISTANT, answer))))
        val paragraph = rule.onNodeWithText("Deuxième paragraphe avec un lien dedans.")
        val link = with(rule.onNodeWithText("Deuxième paragraphe avec un lien dedans.").fetchSemanticsNode()) {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            config[SemanticsActions.GetTextLayoutResult].action!!(results)
            results.single().getBoundingBox(29).center
        }
        paragraph.performTouchInput { down(link); up() }
        assertEquals(listOf("https://a.fr"), opened)
        paragraph.performTouchInput { swipeUp() }
        rule.onNodeWithContentDescription("Copier le code").performClick()
        assertTrue(requests.isEmpty())
        paragraph.performTouchInput { longClick(link) }
        assertEquals(1, requests.size)
        assertEquals("le lien ne s'ouvre pas au relachement", 1, opened.size)
        assertTrue(pressed().let { it.isNotEmpty() && "lien".endsWith(it) })
    }

    @Test
    fun liveThinkingAndLongTextsWorkTheSame() {
        val pasted = (1..700).joinToString("\n") { "ligne numero $it" }
        chat(
            ChatUiState(
                "c", false, loaded = true, generating = true, thinkingOverrides = mapOf("a" to ThinkingMode.PREVIEW),
                thread = uiThread(uiMessage("u", Role.USER, pasted), uiMessage("a", Role.ASSISTANT, "", MessageStatus.STREAMING)),
            ),
            mapOf("a" to StreamingText("Bloc fini.\n\nBloc ouv", "Je pense donc.\n\nEncore")),
        )
        rule.onNodeWithText("ligne numero 1\n", substring = true).performTouchInput { longClick(Offset(1f, 5f)) }
        assertEquals("ligne", pressed())
        assertEquals("tel quel et en entier", pasted, requests.last().build().doc.text)
        for ((shown, word, whole) in listOf(
            Triple("Je pense donc.\nEncore", "Je", "Je pense donc.\n\nEncore"),
            Triple("Bloc fini.", "Bloc", "Bloc fini.\n\nBloc ouv"),
            Triple("Bloc ouv", "Bloc", "Bloc fini.\n\nBloc ouv"),
        )) {
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(shown))
            rule.onNodeWithText(shown).performTouchInput { longClick(Offset(3f, 10f)) }
            assertEquals(word, pressed())
            assertEquals(whole, requests.last().build().doc.text)
        }
    }

    @Test
    fun screenReadersAndTheMenuHaveTheSameAction() {
        chat(ChatUiState("c", false, loaded = true, thread = uiThread(uiMessage("a", Role.ASSISTANT, answer))))
        val actions = rule.onNodeWithText("Premier paragraphe court.").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!
        rule.runOnUiThread { actions.single { it.label == "Sélectionner le texte" }.action() }
        assertEquals("Premier", pressed())
        rule.onNodeWithContentDescription("Plus d'actions sur le message").performClick()
        rule.onNodeWithText("Sélectionner le texte").performClick()
        assertEquals("(rien)", pressed())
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

    /** Le looper en pause de Robolectric ne vide pas tout seul les `post` de la vue. */
    private fun awaitWord(view: SelectionTextView) = rule.waitUntil(20_000) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        view.hasSelection()
    }

    private fun SelectionTextView.selected() = text.substring(selectionStart, selectionEnd)

    @Test
    fun theWordIsSelectedAndTheSelectionCrossesParagraphs() {
        val md = (1..60).joinToString("\n\n") { "Le paragraphe **numero** $it raconte Mira$it." }
        val at = app.fwchat.ui.markdown.SelectionDoc.of(app.fwchat.ui.markdown.parseMarkdown(md)).text.indexOf("Mira40") + 2
        var dark by mutableStateOf(false)
        val copied = mutableListOf<String>()
        val view = show(SelectionRequest.markdown(md).at(app.fwchat.ui.markdown.SelectionPosition.Absolute(at)), { dark }, { copied += it; true })
        awaitWord(view)
        assertEquals("Mira40", view.selected())
        assertTrue("deja a la bonne hauteur", (view.parent as SelectionScrollView).scrollY > 0)
        rule.shot("selection")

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
        val view = show(SelectionRequest.markdown(md).at(app.fwchat.ui.markdown.SelectionPosition.Absolute(45)), { true })
        awaitWord(view)
        rule.shot("selection-styles", dark = true)
    }

    @Test
    fun aHugeTextOpensAtTheRightPlace() {
        val md = (1..5000).joinToString("\n\n") { "Paragraphe $it avec du **gras** et quelques mots de plus pour remplir." }
        assertTrue(md.length > 300_000)
        val at = app.fwchat.ui.markdown.SelectionDoc.of(app.fwchat.ui.markdown.parseMarkdown(md)).text.indexOf("4321")
        val view = show(SelectionRequest.markdown(md).at(app.fwchat.ui.markdown.SelectionPosition.Absolute(at)))
        awaitWord(view)
        assertEquals("4321", view.selected())
    }
}
