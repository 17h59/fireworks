package app.fwchat.ui.chat

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.fwchat.domain.Compaction
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.CompactionProgress
import app.fwchat.domain.ContextUsage
import app.fwchat.domain.PlacedCompaction
import app.fwchat.domain.Role
import app.fwchat.ui.flModel
import app.fwchat.ui.shot
import app.fwchat.ui.theme.FwChatTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class CompactionUiTest {
    @get:Rule val rule = createComposeRule()

    private val summary = "## Trame\nMira a volé la montre de son frère Tobias et ment à Élias.\n\n## Style\nPrésent, phrases courtes."
    private val compaction = Compaction("k", "c", "a1", CompactionKind.STORY, summary, "nanogpt:z-ai/glm-5.3-flash", 1, 1)
    private val ui = ChatUiState(
        chatId = "c", isDraft = false, loaded = true, modelInfo = flModel("a/b", context = 32_768),
        thread = uiThread(
            uiMessage("u1", Role.USER, "Mira ouvre la porte du phare."),
            uiMessage("a1", Role.ASSISTANT, "La porte grince. Mira retient son souffle."),
            uiMessage("u2", Role.USER, "Elle monte."),
            uiMessage("a2", Role.ASSISTANT, "Les marches sont humides. Elle compte à voix basse, trente-deux, trente-trois."),
            uiMessage("u3", Role.USER, "En haut, quelqu'un attend."),
            uiMessage("a3", Role.ASSISTANT, "« Tu es en retard », dit Élias sans se retourner."),
        ),
        usage = ContextUsage(null, 27_900, 3.4), compaction = PlacedCompaction(compaction, 1, stale = false),
    )

    @Test
    fun dividerOpensTheSummaryAndProgressShows() {
        val calls = Calls()
        var state by mutableStateOf(ui)
        var dark by mutableStateOf(false)
        rule.setContent { ChatFixture(state, dark, callbacks(calls)) }
        rule.shot("compactage-separateur")
        rule.onNodeWithText("Conversation compactée · 2 messages").performClick()
        assertEquals(listOf("summary"), calls.list)
        dark = true
        state = ui.copy(generating = true, compacting = CompactionProgress(1, 3), compaction = PlacedCompaction(compaction, 1, stale = true))
        rule.onNodeWithText("Compactage de la conversation… 2/3").assertExists()
        rule.onNodeWithText("Résumé peut-être dépassé", substring = true).assertExists()
        rule.shot("compactage-en-cours", dark = true)
    }

    @Test
    fun staleSummaryIsAnnouncedNearTheComposer() {
        assertEquals(0, compactionNotes(ui).size)
        assertEquals(true, compactionNotes(ui.copy(compaction = PlacedCompaction(compaction, 1, true))).single().warning)
    }

    @Test
    fun sheetOffersTheKindsAndTheSwitch() {
        val calls = mutableListOf<String>()
        var state by mutableStateOf(ui.copy(compaction = null))
        rule.setContent {
            FwChatTheme(darkTheme = false) {
                Surface { ContextSheetContent(state, contextMeter(state, 0), { calls += "compact:$it" }, { calls += "auto:$it" }, { calls += "open" }) }
            }
        }
        rule.shot("feuille-contexte")
        rule.onNodeWithText("Compacter maintenant").performScrollTo().assertIsEnabled().performClick()
        rule.onNodeWithText("Histoire").performClick()
        rule.onNodeWithText("Compacter maintenant").performClick()
        rule.onNodeWithText("Compactage automatique").performScrollTo().performClick()
        assertEquals(listOf("compact:null", "compact:STORY", "auto:true"), calls)
        state = ui
        rule.onNodeWithText("Compacter maintenant").assertIsNotEnabled()
        rule.onNodeWithText("Lire le résumé (2 messages)").performScrollTo().performClick()
        assertEquals("open", calls.last())
    }

    @Test
    fun summaryCanBeCorrectedRedoneOrUndone() {
        val calls = mutableListOf<String>()
        var dark by mutableStateOf(false)
        rule.setContent {
            FwChatTheme(darkTheme = dark) {
                Surface { SummarySheetContent(PlacedCompaction(compaction, 1, false), false, { calls += it }, { calls += "redo:$it" }, { calls += "undo" }) }
            }
        }
        rule.shot("resume")
        rule.onNodeWithText("Enregistrer").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("corrigé")
        rule.onNodeWithText("Enregistrer").performClick()
        rule.onNodeWithText("Auto").performScrollTo().performClick()
        rule.onNodeWithText("Refaire le résumé").performScrollTo().performClick()
        rule.onNodeWithText("Annuler le compactage").performScrollTo().performClick()
        assertEquals(listOf("corrigé", "redo:null", "undo"), calls)
        dark = true
        rule.shot("resume", dark = true)
    }
}
