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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fwchat.domain.AsideEdits
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.EditBatch
import app.fwchat.domain.EditState
import app.fwchat.domain.MessageEdit
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
import app.fwchat.ui.shot
import app.fwchat.ui.theme.FwChatTheme
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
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
class EditsUiTest {
    @get:Rule val rule = createComposeRule()

    private val thread = uiThread(
        uiMessage("u", Role.USER, "Je m'assois et je pose mon briquet à côté de la tasse."),
        uiMessage("a", Role.ASSISTANT, "Mira tire sur sa cigarette, puis regarde la mer."),
    )
    private fun batch(vararg states: EditState, id: String = "b", partial: Boolean = false) = EditBatch(
        id, "c", "Mira ne doit pas fumer, enlève-le partout", 1_760_000_000_000, partial,
        listOf(
            MessageEdit("$id-1", "u", false, "Je m'assois et je pose mon briquet à côté de la tasse.", "Je m'assois et je pose mon carnet à côté de la tasse.", states[0]),
            MessageEdit("$id-2", "a", false, "Mira tire sur sa cigarette, puis regarde la mer.", "Mira boit une gorgée de café, puis regarde la mer.", states[1]),
            MessageEdit("$id-3", "k", true, "Mira, fumeuse, attend.", "Mira attend.", states[2]),
        ),
    )
    private val undone = mutableListOf<Pair<List<String>, Boolean>>()
    private val visited = mutableListOf<String>()
    private fun context(vararg batches: EditBatch) = EditsContext(batches.toList(), thread, { ids, force -> undone += ids to force }, { visited += it })

    private fun show(dark: () -> Boolean, content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        FwChatTheme(darkTheme = dark()) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.scrim) {
                Box(contentAlignment = Alignment.BottomCenter) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) { Column { content() } }
                }
            }
        }
    }

    @Test
    fun theResultCanBeSeenAndUndone() {
        var dark by mutableStateOf(false)
        var edits by mutableStateOf(context(batch(EditState.ACTIVE, EditState.ACTIVE, EditState.ACTIVE)))
        val state = AsideState(
            listOf(
                AsideEntry(
                    0, "Mira ne doit pas fumer, enlève-le partout",
                    AsideUpdate(StreamingText("Mira boit son café au lieu de fumer, et son briquet est devenu un carnet.", ""), edits = AsideEdits("b", 2, summary = true)),
                    running = false,
                ),
            ),
        )
        show({ dark }) { AsideContent(state, AsideActions({}, {}, {}, {}, { true }, {}), edits) }
        rule.onNodeWithText("2 messages modifiés, et le résumé").assertExists()
        rule.shot("btw-modifie")
        dark = true
        rule.shot("btw-modifie", dark = true)
        dark = false
        rule.onNodeWithText("Voir").performClick()
        rule.onNodeWithText("Résumé du début").assertExists()
        rule.shot("btw-modifie-detail")
        dark = true
        rule.shot("btw-modifie-detail", dark = true)
        rule.onNodeWithText("Message 2 · IA").performClick()
        assertEquals(listOf("a"), visited)
        rule.onAllNodesWithText("Rétablir")[1].performClick()
        rule.onNodeWithText("Annuler").performClick()
        assertEquals(listOf(listOf("b-2") to false, listOf("b-1", "b-2", "b-3") to false), undone)

        // Un message a encore change: rien n'est ecrase sans le dire.
        undone.clear()
        edits = context(batch(EditState.REVERTED, EditState.CHANGED, EditState.REVERTED))
        rule.onNodeWithText("1 texte a encore changé depuis : le rétablir effacerait ce changement.").assertExists()
        rule.shot("btw-modifie-conflit", dark = true)
        dark = false
        rule.shot("btw-modifie-conflit")
        dark = true
        rule.onAllNodesWithText("Rétablir quand même")[0].performClick()
        assertEquals(listOf(listOf("b-2") to true), undone)

        edits = context(batch(EditState.REVERTED, EditState.REVERTED, EditState.GONE))
        rule.onNodeWithText("Modifications annulées").assertExists()
        assertTrue(rule.onAllNodesWithText("Annuler").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aStopSaysNothingChanged() {
        val state = AsideState(listOf(AsideEntry(0, "q", AsideUpdate(StreamingText("", ""), pending = 3), running = false, stopped = true)))
        show({ false }) { AsideContent(state, AsideActions({}, {}, {}, {}, { true }, {})) }
        rule.onNodeWithText("Interrompu : aucun message n'a été modifié.").assertExists()
    }

    @Test
    fun theSheetListsPastRequests() {
        val all = EditState.ACTIVE
        val context = context(batch(all, all, all, id = "b2", partial = true), batch(EditState.REVERTED, EditState.REVERTED, EditState.REVERTED))
        var dark by mutableStateOf(false)
        show({ dark }) { EditsSheetContent(context) }
        rule.onNodeWithText("Tout n'a peut-être pas été revu : relis, ou refais la demande.").assertExists()
        rule.shot("btw-historique")
        dark = true
        rule.shot("btw-historique", dark = true)
        assertTrue(undoMenuDetail(context.batches)!!.endsWith(" · 2 messages"))
        assertNull(undoMenuDetail(context.batches.drop(1)))
    }

    @Test
    fun theMenuEntryAppearsOnlyWhenThereIsSomethingToUndo() {
        var batches by mutableStateOf(emptyList<EditBatch>())
        var clicks = 0
        var dark by mutableStateOf(false)
        show({ dark }) {
            androidx.compose.material3.DropdownMenuItem(text = { androidx.compose.material3.Text("Copier toute la conversation") }, onClick = {})
            UndoEditsMenuItem(batches) { clicks++ }
        }
        rule.onNodeWithText("Annuler les modifications de /btw").assertDoesNotExist()
        batches = listOf(batch(EditState.ACTIVE, EditState.ACTIVE, EditState.ACTIVE))
        rule.onNodeWithText("Annuler les modifications de /btw", substring = true).performClick()
        assertEquals(1, clicks)
        rule.shot("btw-menu")
        dark = true
        rule.shot("btw-menu", dark = true)
    }

    @Test
    fun goingToAMessageShowsItsBeginning() {
        val long = uiThread(*Array(30) { i -> uiMessage("m$i", if (i % 2 == 0) Role.USER else Role.ASSISTANT, "Debut $i\n\n" + "Un paragraphe.\n\n".repeat(i % 7 * 3 + 1)) })
        val following = mutableStateOf(false)
        lateinit var list: androidx.compose.foundation.lazy.LazyListState
        lateinit var scope: kotlinx.coroutines.CoroutineScope
        rule.setContent {
            list = androidx.compose.foundation.lazy.rememberLazyListState()
            scope = androidx.compose.runtime.rememberCoroutineScope()
            FwChatTheme {
                MessageList(
                    ChatUiState("c", false, loaded = true, thread = long),
                    androidx.compose.runtime.remember { mutableStateOf(emptyMap()) }, callbacks(), list, following,
                )
            }
        }
        for (target in listOf(0, 13, 6, 27, 1)) {
            rule.runOnIdle { following.value = false; scope.launch { list.scrollToMessage(long, target) } }
            rule.waitForIdle()
            assertTrue("$target ${list.layoutInfo.totalItemsCount} ${list.layoutInfo.visibleItemsInfo.map { it.key }}", list.layoutInfo.visibleItemsInfo.any { it.key in setOf("m:m$target:user", "m:m$target:who") } )
        }
    }
}
