package app.fwchat.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fwchat.domain.ContextUsage
import app.fwchat.domain.PlanInfo
import app.fwchat.ui.flModel
import app.fwchat.ui.shot
import app.fwchat.ui.theme.FwChatTheme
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
class ContextMeterTest {
    @get:Rule val rule = createComposeRule()

    private fun ui(measured: Int?, next: Int = 1000, context: Int = 128_000) = ChatUiState(
        chatId = "c", isDraft = false, loaded = true, modelInfo = flModel("a/b", context = context),
        usage = ContextUsage(measured, next, 4.0),
    )

    @Test
    fun measuredUntilSomethingIsTyped() {
        assertEquals("12,4k / 128k", contextMeter(ui(12_431), 0)!!.label.replace('.', ','))
        val typing = contextMeter(ui(12_431, next = 12_000), 400)!!
        assertEquals(12_100, typing.tokens)
        assertTrue(typing.label.startsWith("≈ "))
        assertTrue(contextMeter(ui(null), 0)!!.estimated)
        assertNull(contextMeter(ui(5).copy(usage = null), 0))
    }

    @Test
    fun limitFollowsThePlanAndMayBeUnknown() {
        val plan = PlanInfo(name = "p", maxContextLength = 32_768, concurrency = 4, credits = null)
        assertEquals(32_768, contextMeter(ui(100).copy(plan = plan), 0)!!.limit)
        val unknown = contextMeter(ui(1500, context = 0), 0)!!
        assertEquals("1,5k tokens", unknown.label)
        assertNull(unknown.fraction)
        assertFalse(unknown.nearLimit)
        assertTrue(contextMeter(ui(110_000), 0)!!.nearLimit)
    }

    @Test
    fun barSpeaksPlainlyAndOpensTheSheet() {
        var opened = false
        rule.setContent {
            FwChatTheme(darkTheme = false) {
                Surface { Column { ContextMeterBar(contextMeter(ui(110_000), 0)!!, { opened = true }) } }
            }
        }
        rule.shot("compteur-proche")
        rule.onNodeWithContentDescription("Contexte utilisé", substring = true).assertHasClickAction().performClick()
        assertTrue(opened)
    }

    @Test
    fun sheetGivesTheDetail() {
        rule.setContent { FwChatTheme(darkTheme = false) { Surface { ContextSheetContent(ui(64_000), contextMeter(ui(64_000), 0)) } } }
        rule.onNodeWithText("(50 %)", substring = true).assertExists()
    }
}
