package app.fwchat.ui.chat

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
import app.fwchat.ui.markdown.SelectionDoc
import app.fwchat.ui.markdown.TextSelection
import app.fwchat.ui.markdown.clearsSelectionOutside
import app.fwchat.ui.markdown.parseMarkdown
import app.fwchat.ui.shot
import app.fwchat.ui.theme.FwChatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Selection a meme la conversation: vrais appuis longs, vraies poignees, vrai presse-papiers. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", shadows = [NoMagnifier::class])
class InPlaceSelectionTest {
    // v2: les coroutines passent par une file, comme sur l'appareil, au lieu de reprendre sur place dans un autre thread.
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var ui by mutableStateOf(ChatUiState("c", false, loaded = true))
    private val live = mutableStateOf<Map<String, StreamingText>>(emptyMap())
    /** Le suivi du bas se rallume seul sur une liste courte: eteint pour de bon, sauf dans le test qui en parle. */
    private var follow = false
    private val following = object : MutableState<Boolean> {
        private val state = mutableStateOf(false)
        override var value: Boolean
            get() = state.value
            set(v) { state.value = v && follow }
        override fun component1() = value
        override fun component2(): (Boolean) -> Unit = { value = it }
    }
    private var dark by mutableStateOf(false)
    private lateinit var list: LazyListState
    private val selection = TextSelection()
    private val opened = mutableListOf<String>()

    private fun chat(vararg messages: Message) {
        ui = ui.copy(thread = uiThread(*messages))
        list = LazyListState()
        rule.setContent {
            FwChatTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.clearsSelectionOutside(selection)) {
                            Text("Barre du haut", Modifier.testTag("barre"))
                            Box(Modifier.weight(1f)) { MessageList(ui, live, callbacks(), list, following, selection = selection) }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun assistant(text: String, id: String = "a", status: MessageStatus = MessageStatus.COMPLETE) = uiMessage(id, Role.ASSISTANT, text, status)

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult = mutableListOf<TextLayoutResult>().also {
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it)
    }.single()

    /** Rectangle du caractere [word] + [at], dans la fenetre. */
    private fun charRect(text: String, word: String, last: Boolean = false): Rect {
        val node = rule.onNode(hasText(text, substring = true))
        val l = layout(node)
        val i = l.layoutInput.text.text.indexOf(word) + if (last) word.length - 1 else 0
        return l.getBoundingBox(i).translate(node.fetchSemanticsNode().positionInWindow)
    }

    private fun press(text: String, word: String) {
        val node = rule.onNode(hasText(text, substring = true))
        val l = layout(node)
        node.performTouchInput { longClick(l.getBoundingBox(l.layoutInput.text.text.indexOf(word) + 1).center) }
        rule.waitForIdle()
    }

    private val handle = SemanticsMatcher("poignee") { n -> n.config.any { (k, v) -> k.name == "SelectionHandleInfo" && "visible=true" in v.toString() } }
    private fun handles() = rule.onAllNodes(handle, useUnmergedTree = true)

    private fun handleAt(start: Boolean): SemanticsNodeInteraction {
        val both = handles()
        val nodes = both.fetchSemanticsNodes()
        val i = nodes.indices.single { n ->
            val info = nodes[n].config.first { it.key.name == "SelectionHandleInfo" }.value.toString()
            ("SelectionStart" in info) == start
        }
        return both[i]
    }

    /** Tire une poignee jusqu'a [to] (fenetre), par petits pas. */
    private fun drag(start: Boolean, to: Offset, steps: Int = 12) {
        val h = handleAt(start)
        val from = if (start) Offset(selectedRect().first.left, selectedRect().first.bottom) else Offset(selectedRect().second.right, selectedRect().second.bottom)
        val step = (to - from) / steps.toFloat()
        h.performTouchInput {
            down(center)
            moveBy(step / step.getDistance() * viewConfiguration.touchSlop, 16) // le seuil est mange par le geste
            repeat(steps) { moveBy(step, 16) }
            up()
        }
        rule.waitForIdle()
    }

    private var ends: Pair<Rect, Rect>? = null
    private fun selectedRect() = ends!!
    private fun select(text: String, word: String) {
        press(text, word)
        ends = charRect(text, word) to charRect(text, word, last = true)
    }

    private fun copied(): String {
        val m = rule.activity.getSystemService(ClipboardManager::class.java)
        rule.runOnUiThread { m.clearPrimaryClip() }
        rule.runOnUiThread { rule.activity.dispatchKeyEvent(android.view.KeyEvent(0, 0, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_C, 0, android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_CTRL_LEFT_ON)) }
        rule.waitForIdle()
        return m.primaryClip?.getItemAt(0)?.text?.toString() ?: "(rien)"
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private val rich = "# La veillee\n\nMira monte les marches.\n\nElle note le code.\n\n- Tomas attend\n- Le vent se leve\n\n" +
        "| Nuit | Vent |\n|---|---|\n| une | Ouest |\n\n```kotlin\nval lampe = true\n```\n\nPuis le silence."

    @Test
    fun theHandlesCrossEveryKindOfBlock() {
        chat(uiMessage("u", Role.USER, "Raconte la nuit"), assistant(rich))
        select("Mira monte", "monte")
        assertEquals("monte", copied())
        handles().assertCountEquals(2)
        rule.shot("selection-mot")
        drag(start = false, to = charRect("Puis le silence", "silence", last = true).let { Offset(it.right + 2, it.center.y) })
        assertEquals(
            "monte les marches.\n\nElle note le code.\n\n• Tomas attend\n• Le vent se leve\n\nNuit\tVent\nune\tOuest\n\nval lampe = true\n\nPuis le silence.",
            copied().trimEnd(),
        )
        rule.shot("selection-chat")
        dark = true
        rule.shot("selection-chat", dark = true)
    }

    /** Meme texte que la vue plein ecran, quelle que soit la mise en page. */
    @Test
    fun theCopiedTextIsReadable() {
        val cases = listOf(
            rich, "- a\n  - b\n    1. c\n    2. d\n- [x] fait\n- [ ] a faire\n\nfin", "1. un\n\n   suite\n\n2. deux",
            "> cite\n>\n> encore\n\napres", "avant\n\n---\n\napres", "| a | b | c |\n|--|--|--|\n| | 2 | |\n| x | | z |", "Soit\n\n$$\nx^2\n$$\n\nfin",
        )
        chat(assistant("vide"))
        for (md in cases) {
            ui = ui.copy(thread = uiThread(assistant(md)))
            rule.waitForIdle()
            rule.runOnIdle { selection.state.selectAll() }
            val expected = SelectionDoc.of(parseMarkdown(md)).text
            assertEquals(expected.replace(Regex("\t+(\n|$)"), "$1"), rule.runOnIdle { selection.readable() }.trimEnd())
            rule.runOnIdle { selection.clear() }
        }
    }

    /** Le defaut d'origine: un conteneur par bloc enferme la selection dans son paragraphe. */
    @Test
    fun onePerBlockWouldTrapTheSelection() {
        rule.setContent {
            LazyColumn {
                item { SelectionContainer { Text("Mira monte les marches.") } }
                item { SelectionContainer { Text("Elle note le code.") } }
            }
        }
        select("Mira monte", "monte")
        drag(start = false, to = charRect("Elle note", "code", last = true).center)
        assertEquals("monte les marches.", copied())
    }

    private fun numbered(n: Int) = (1..n).joinToString("\n\n") { "Paragraphe numero$it raconte la suite de la veillee, assez long pour deux lignes." }
    private fun scroller() = rule.onNode(hasScrollToIndexAction())
    private fun swipe(up: Boolean, times: Int = 1) {
        repeat(times) { scroller().performTouchInput { if (up) swipeUp(durationMillis = 120) else swipeDown(durationMillis = 120) } }
        rule.waitForIdle()
    }
    private fun first() = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset

    @Test
    fun itSurvivesScrollingFarAway() {
        chat(assistant(numbered(300)))
        rule.waitUntil(20_000) { list.layoutInfo.totalItemsCount > 300 }
        rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(0) } }
        select("numero3 ", "numero3")
        drag(start = false, to = charRect("numero5 ", "raconte", last = true).let { Offset(it.right, it.center.y) })
        val expected = copied()
        assertTrue(expected, expected.startsWith("numero3 raconte") && expected.endsWith("\n\nParagraphe numero5 raconte"))
        swipe(up = true, times = 6)
        assertTrue(list.firstVisibleItemIndex > 20)
        handles().assertCountEquals(0)
        assertEquals(expected, copied())
        // Rien d'autre ne la fait disparaitre: compteur, autre generation, statut.
        ui = ui.copy(generating = true, thread = ui.thread + uiThread(uiMessage("u2", Role.USER, "Encore"), assistant("", "b", MessageStatus.STREAMING)))
        rule.waitForIdle()
        live.value = mapOf("b" to StreamingText("Debut.", ""))
        rule.waitForIdle()
        assertEquals(expected, copied())
        rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(0) } }
        rule.waitForIdle()
        handles().assertCountEquals(2)
        assertEquals(expected, copied())
    }

    @Test
    fun aHandleAtTheEdgeScrollsTheList() {
        chat(assistant(numbered(300)))
        rule.waitUntil(20_000) { list.layoutInfo.totalItemsCount > 300 }
        rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(0) } }
        select("numero2 ", "numero2")
        val h = handleAt(start = false)
        val from = selectedRect().second
        val bottom = scroller().fetchSemanticsNode().boundsInWindow.bottom
        h.performTouchInput {
            down(center)
            val step = (bottom + 40 - from.bottom) / 20
            repeat(20) { moveBy(Offset(0f, step), 16) }
            repeat(400) { moveBy(Offset(if (it % 2 == 0) 1f else -1f, 0f), 16) } // le doigt tremble sur le bord
            up()
        }
        rule.waitForIdle()
        assertTrue("la liste a defile: ${first()}", list.firstVisibleItemIndex > 8)
        val text = copied()
        val numbers = Regex("numero(\\d+)").findAll(text).map { it.groupValues[1].toInt() }.toList()
        assertEquals("aucun paragraphe saute", (2..numbers.last()).toList(), numbers)
        assertTrue(numbers.last() > 18)

        // Puis vers le haut, avec l'autre poignee hors ecran.
        val up = handleAt(start = false)
        val top = scroller().fetchSemanticsNode().boundsInWindow.top
        val before = list.firstVisibleItemIndex
        up.performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, (top - 80 - bottom) / 20), 16) }
            repeat(200) { moveBy(Offset(if (it % 2 == 0) 1f else -1f, 0f), 16) }
            up()
        }
        rule.waitForIdle()
        assertTrue("remonte: $before -> ${first()}", list.firstVisibleItemIndex < before)
        assertTrue(copied().length < text.length)
    }

    @Test
    fun onlyOneSelectionAndTapsOrBackClearIt() {
        chat(uiMessage("u", Role.USER, "Raconte la nuit"), assistant("Mira monte les marches.\n\nElle note le code."))
        select("Mira monte", "monte")
        press("Raconte", "nuit")
        handles().assertCountEquals(2)
        assertEquals("nuit", copied())
        back()
        assertFalse(selection.active)
        handles().assertCountEquals(0)

        press("Elle note", "note")
        rule.onNodeWithText("Mira monte les marches.").performClick()
        assertFalse(selection.active)
        press("Elle note", "note")
        assertTrue(selection.active)
        rule.onNodeWithTag("barre").performClick()
        assertFalse(selection.active)
        press("Elle note", "note")
        scroller().performTouchInput { down(Offset(centerX, bottom - 5)); up() }
        rule.waitForIdle()
        assertFalse(selection.active)
    }

    @Test
    fun linksAndButtonsKeepTheirGestures() {
        val calls = Calls()
        chat(assistant("Voir le [lien](https://a.fr) dedans.\n\n```\nval code = 1\n```"))
        val node = rule.onNodeWithText("Voir le lien dedans.")
        val link = layout(node).getBoundingBox(10).center
        node.performTouchInput { down(link); up() }
        assertEquals(listOf("https://a.fr"), opened)
        node.performTouchInput { longClick(link) }
        rule.waitForIdle()
        assertEquals("un appui long n'ouvre pas le lien", 1, opened.size)
        assertEquals("lien", copied())
        rule.shot("selection-lien")
        back()
        // A cote d'une ligne courte: le dernier mot.
        node.performTouchInput { longClick(Offset(width + 60f, centerY)) }
        rule.waitForIdle()
        assertEquals("dedans", copied().trimEnd('.'))
        back()
        rule.onNodeWithContentDescription("Copier le code").performClick()
        rule.waitForIdle()
        assertEquals("val code = 1", rule.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        assertTrue(calls.list.isEmpty())
    }

    @Test
    fun aLinkAtTheStartOfAParagraph() {
        chat(assistant("Avant tout.\n\n[Mira](https://a.fr) monte.\n\nFin."))
        val node = rule.onNodeWithText("Mira monte.")
        node.performTouchInput { longClick(layout(node).getBoundingBox(1).center) }
        rule.waitForIdle()
        assertTrue(opened.isEmpty())
        assertEquals("Mira", copied())
        handles().assertCountEquals(2)
        assertEquals(1, selection.state.selectedTexts.size)
    }

    @Test
    fun aStreamingAnswerHoldsStillWhileSelected() {
        follow = true
        following.value = true
        ui = ui.copy(generating = true)
        val open = "Bloc encore ouv"
        live.value = mapOf("a" to StreamingText("${numbered(12)}\n\n$open", ""))
        chat(assistant("", status = MessageStatus.STREAMING))
        assertFalse(list.canScrollForward)
        select("numero12 ", "numero12")
        drag(start = false, to = charRect(open, "encore", last = true).let { Offset(it.right, it.center.y) })
        val expected = copied()
        assertTrue(expected, expected.startsWith("numero12") && expected.endsWith("\n\nBloc encore"))
        val place = first()
        repeat(8) { i ->
            live.value = mapOf("a" to StreamingText("${numbered(12)}\n\n${open}ert." + "\n\nSuite $i.".repeat(i + 1), ""))
            rule.waitForIdle()
        }
        assertEquals(expected, copied())
        assertEquals("pas de suivi du bas", place, first())
        rule.onNode(hasText(open)).assertIsDisplayed()
        back()
        rule.onNode(hasText("${open}ert.")).assertExists()
        assertFalse("le suivi reprend", list.canScrollForward)
        assertTrue(following.value)
    }

    @Test
    fun theEndOfTheAnswerKeepsTheSelectionInItsClosedBlocks() {
        ui = ui.copy(generating = true)
        live.value = mapOf("a" to StreamingText("Mira monte.\n\nElle note.\n\nPuis", ""))
        chat(assistant("", status = MessageStatus.STREAMING))
        select("Mira monte", "monte")
        drag(start = false, to = charRect("Elle note", "note", last = true).let { Offset(it.right, it.center.y) })
        assertEquals("monte.\n\nElle note", copied())
        ui = ui.copy(generating = false, thread = uiThread(assistant("Mira monte.\n\nElle note.\n\nPuis le silence.")))
        rule.waitForIdle()
        rule.onNodeWithText("Puis le silence.").assertExists()
        assertEquals("monte.\n\nElle note", copied())
        // Message supprime: plus rien de selectionne, et une nouvelle selection marche.
        ui = ui.copy(thread = uiThread(uiMessage("u", Role.USER, "Autre chose")))
        rule.waitForIdle()
        assertFalse(selection.active)
        press("Autre", "chose")
        assertEquals("chose", copied())
    }

    @Test
    fun thinkingAndLongUserMessages() {
        val pasted = (1..700).joinToString("\n") { "ligne numero $it" }
        ui = ui.copy(thinkingOverrides = mapOf("a" to ThinkingMode.FULL))
        chat(uiMessage("u", Role.USER, pasted), assistant("Reponse.").copy(reasoning = "Je pense donc.\n\nEncore un peu."))
        press("ligne numero 1\n", "numero")
        assertEquals("numero", copied())
        back()
        rule.onNodeWithText("Tout afficher", substring = true).performClick()
        rule.waitForIdle()
        rule.runOnIdle { selection.state.selectAll() }
        assertTrue(pasted.startsWith(rule.runOnIdle { selection.readable() }.take(4_000)))
        back()
        scroller().performScrollToNode(hasText("Encore un peu."))
        select("Je pense", "pense")
        drag(start = false, to = charRect("Reponse.", "Reponse.", last = true).let { Offset(it.right, it.center.y) })
        assertEquals("pense donc.\n\nEncore un peu.\n\nReponse.", copied())
        // Replier la reflexion emporte la selection.
        ui = ui.copy(thinkingOverrides = emptyMap())
        rule.waitForIdle()
        assertFalse(selection.active)
    }

    @Test
    fun answersToASideQuestion() {
        val entry = { id: Int, text: String -> AsideEntry(id, "Question $id", AsideUpdate(StreamingText(text, "")), running = false) }
        rule.setContent {
            FwChatTheme(darkTheme = false) {
                Surface { AsideContent(AsideState(listOf(entry(1, "Mira monte.\n\n- Elle note"), entry(2, "Tomas attend."))), AsideActions({}, {}, {}, {}, { true }, {})) }
            }
        }
        rule.waitForIdle()
        select("Mira monte", "monte")
        drag(start = false, to = charRect("Elle note", "note", last = true).let { Offset(it.right, it.center.y) })
        assertEquals("monte.\n\n• Elle note", copied())
        press("Tomas", "attend")
        handles().assertCountEquals(2)
        assertEquals("attend", copied())
    }

    @Test
    fun aHugeAnswerStaysFluid() {
        val md = numbered(3_600)
        assertTrue(md.length > 300_000)
        chat(assistant(md))
        rule.waitUntil(20_000) { list.layoutInfo.totalItemsCount > 3_600 }
        rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(1_800) } }
        rule.waitForIdle()
        val tb = System.nanoTime()
        swipe(up = true, times = 4)
        println("PERF selection sans selection: defiler ${(System.nanoTime() - tb) / 1_000_000} ms")
        rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(1_800) } }
        select("numero1802 ", "numero1802")
        val h = handleAt(start = false)
        val from = selectedRect().second.bottom
        val bottom = scroller().fetchSemanticsNode().boundsInWindow.bottom
        val t0 = System.nanoTime()
        h.performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, (bottom + 60 - from) / 20), 16) }
            repeat(1500) { moveBy(Offset(if (it % 2 == 0) 1f else -1f, 0f), 16) }
            up()
        }
        rule.waitForIdle()
        val t1 = System.nanoTime()
        val n = selection.state.selectedTexts.size
        swipe(up = true, times = 4)
        val t2 = System.nanoTime()
        println("PERF selection $n paragraphes, etirer ${(t1 - t0) / 1_000_000} ms / 1520 mouvements, defiler ${(t2 - t1) / 1_000_000} ms, premier ${first()}")
        assertTrue(n > 40)
        val numbers = Regex("numero(\\d+)").findAll(copied()).map { it.groupValues[1].toInt() }.toList()
        assertEquals((1802..numbers.last()).toList(), numbers)
    }
}
