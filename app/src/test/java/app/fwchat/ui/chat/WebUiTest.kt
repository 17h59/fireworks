package app.fwchat.ui.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
import app.fwchat.domain.WebSource
import app.fwchat.domain.WebTrace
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
class WebUiTest {
    @get:Rule val rule = createComposeRule()

    private val web = WebTrace(
        listOf("horaires marée Brest"),
        listOf(WebSource("Marées à Brest : horaires et coefficients", "https://maree.shom.fr/harbor/BREST"), WebSource("Phare de Kerval", "https://www.kerval.example/phare")),
    )

    @Test
    fun statusThenSources() {
        val opened = mutableListOf<String>()
        val q = uiMessage("u", Role.USER, "À quelle heure est la marée basse à Brest ?")
        val live = mutableStateOf(mapOf("a" to StreamingText("Je vérifie les horaires.", "", "Recherche : horaires marée Brest")))
        var on by mutableStateOf(true)
        var ui by mutableStateOf(
            ChatUiState("c", false, loaded = true, generating = true, thread = uiThread(q, uiMessage("a", Role.ASSISTANT, "", MessageStatus.STREAMING))),
        )
        var dark by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }) {
                ChatFixture(ui, dark, streaming = remember { live }) {
                    Composer("", {}, ui.generating, false, {}, {}, imageActions = ImageActions({}, {}), webSearch = on, onWebSearch = { on = it })
                }
            }
        }
        rule.onNodeWithText("Recherche : horaires marée Brest").assertExists()
        rule.shot("web-recherche")
        rule.onNodeWithContentDescription("Recherche web").assertIsOn().performClick()
        rule.onNodeWithContentDescription("Recherche web").assertIsOff()
        dark = true
        ui = ui.copy(
            generating = false,
            thread = uiThread(q, uiMessage("a", Role.ASSISTANT, "Marée basse à **4 h 20** ([Shom](https://maree.shom.fr)).").copy(web = web)),
        )
        rule.onNodeWithText("2 sources").performClick()
        rule.onNodeWithText("Phare de Kerval").performClick()
        assertEquals(listOf("https://www.kerval.example/phare"), opened)
        rule.shot("web-sources", dark = true)
    }

    @Test
    fun theNoticeNamesTheService() {
        var accepted = false
        rule.setContent { FwChatTheme(darkTheme = false) { WebNoticeDialog({ accepted = true }, {}) } }
        rule.onNodeWithText("Exa (exa.ai)", substring = true).assertExists()
        rule.onNodeWithText("Activer").performClick()
        assertTrue(accepted)
    }

    @Test
    fun copiedConversationListsTheSources() {
        val text = ConversationFormatter.format("T", null, null, listOf(uiMessage("a", Role.ASSISTANT, "Oui.").copy(web = web)))
        assertTrue(text, "Oui.\n\nSources :\n- Marées à Brest : horaires et coefficients : https://maree.shom.fr/harbor/BREST" in text)
    }
}
