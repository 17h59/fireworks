package app.fwchat.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideEdits
import app.fwchat.domain.AsideTurn
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
import app.fwchat.ui.shot
import app.fwchat.ui.theme.FwChatTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class AsideUiTest {
    @get:Rule val rule = createComposeRule()

    private fun update(text: String, error: String? = null) = AsideUpdate(StreamingText(text, ""), error = error)

    @Test
    fun theControllerKeepsTheExchangeUntilClosed() {
        val engine = RecordingEngine()
        val asides = AsideController(engine, CoroutineScope(Dispatchers.Unconfined))
        fun ask(q: String) = asides.ask(q) { turns -> AsideAsk("c", "m", null, turns, q) }
        asides.open()
        ask(" ")
        assertEquals(AsideState(), asides.state.value)
        engine.asideReply = { flowOf(update("Une"), update("Une réponse")) }
        ask("un")
        engine.asideReply = { flow { emit(update("deb")); awaitCancellation() } }
        ask("deux")
        assertEquals(listOf(AsideTurn("un", "Une réponse")), engine.asides[1].turns)
        ask("refusée pendant la réponse")
        assertEquals(2, engine.asides.size)
        asides.stop()
        val stopped = asides.state.value!!.entries.last()
        assertTrue(stopped.stopped && !stopped.running && stopped.result.text.content == "deb")
        engine.asideReply = { flowOf(update("", "panne")) }
        asides.retry { turns, q -> AsideAsk("c", "m", null, turns, q) }
        assertEquals(listOf("un", "deux"), asides.state.value!!.entries.map { it.question })
        assertEquals("panne", asides.state.value!!.entries.last().result.error)
        asides.close()
        assertNull(asides.state.value)
    }

    @Test
    fun stoppingAndSavingNeverOverlap() {
        val engine = RecordingEngine()
        val asides = AsideController(engine, CoroutineScope(Dispatchers.Unconfined))
        fun ask() = asides.ask("retire") { turns -> AsideAsk("c", "m", null, turns, "retire") }
        engine.asideReply = { flow { emit(update("").copy(pending = 2)); awaitCancellation() } }
        ask()
        asides.stop()
        assertFalse(asides.state.value!!.running)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        engine.asideReply = { a ->
            flow {
                assertTrue(a.mayApply())
                gate.await()
                emit(update("Fait").copy(edits = AsideEdits("b", 2)))
            }
        }
        asides.ask("encore") { turns -> AsideAsk("c", "m", null, turns, "encore") }
        asides.stop()
        assertTrue("trop tard pour arreter", asides.state.value!!.running)
        gate.complete(Unit)
        assertEquals("b", asides.state.value!!.entries.last().result.edits!!.batchId)
        assertFalse(asides.state.value!!.running)
        var late = true
        engine.asideReply = { a -> flow { gate.await(); asides.close(); late = a.mayApply() } }
        asides.ask("fermee") { turns -> AsideAsk("c", "m", null, turns, "fermee") }
        assertFalse(late)
    }

    @Test
    fun insertingKeepsTheDraft() {
        assertEquals("ok", insertInDraft(" ", "ok\n"))
        assertEquals("déjà là\n\nok", insertInDraft("déjà là ", "ok"))
    }

    @Test
    fun theSheetStreamsThenOffersActions() {
        val inserted = mutableListOf<String>()
        val asked = mutableListOf<String>()
        var dark by mutableStateOf(false)
        var state by mutableStateOf(AsideState())
        val actions = AsideActions({ asked += it }, {}, {}, {}, { true }, { inserted += it })
        rule.setContent {
            FwChatTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.scrim) {
                    Box(contentAlignment = Alignment.BottomCenter) {
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                            Column { AsideContent(state, actions) }
                        }
                    }
                }
            }
        }
        rule.onNode(hasSetTextAction()).assertIsFocused().performTextInput("Qui est Mira ?")
        rule.shot("btw-vide")
        rule.onNodeWithContentDescription("Demander").performClick()
        assertEquals(listOf("Qui est Mira ?"), asked)
        state = AsideState(listOf(AsideEntry(0, "Qui est Mira ?")))
        rule.onNodeWithText("Réflexion…").assertExists()
        rule.onNodeWithContentDescription("Arrêter la réponse").assertExists()
        val answer = "Mira est la **gardienne du phare**. Elle a promis à Tomas de ne plus éteindre la lampe."
        state = AsideState(
            listOf(
                AsideEntry(0, "Qui est Mira ?", update(answer).copy(omitted = true), running = false),
                AsideEntry(1, "Et Tomas ?", update("", "Trop de requêtes. Réessaie dans un instant."), running = false),
            ),
        )
        dark = true
        rule.onNodeWithText("Réessayer").assertExists()
        rule.shot("btw-reponse", dark = true)
        rule.onNodeWithText("Copier").performClick()
        rule.onNodeWithText("Insérer dans le message").performClick()
        assertEquals(listOf(answer), inserted)
    }

    @Test
    fun theComposerSuggestsAndSendsWhileGenerating() {
        var draft by mutableStateOf("/")
        var sent = 0
        rule.setContent {
            ChatFixture(
                ChatUiState("c", false, loaded = true, generating = true, thread = uiThread(uiMessage("u", Role.USER, "Raconte une histoire de phare."))), false,
            ) { Composer(draft, { draft = it }, generating = true, sendEnabled = asideReady(draft), onSend = { sent++ }, onStop = {}, webSearch = false, onWebSearch = {}) }
        }
        rule.onNodeWithContentDescription("Arrêter la génération").assertExists()
        rule.shot("btw-suggestion")
        rule.onNodeWithText("/btw · question à part").performClick()
        assertEquals("/btw ", draft)
        rule.onNode(hasSetTextAction()).performTextInput("qui ?")
        assertEquals("curseur a la fin", "/btw qui ?", draft)
        rule.onNodeWithContentDescription("Envoyer").performClick()
        assertEquals(1, sent)
        assertFalse(rule.onAllNodesWithTextCount("/btw · question à part") > 0)
    }
}

private fun asideReady(draft: String) = app.fwchat.domain.AsideText.question(draft) != null
private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String) =
    onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size
