package app.fwchat.data.net

import app.fwchat.domain.ApiMessage
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideTurn
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.EngineEvent
import app.fwchat.domain.FireworksException
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.Role
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.ToolCall
import app.fwchat.domain.WebResult
import app.fwchat.domain.WebSource
import app.fwchat.domain.WebTools
import app.fwchat.domain.WebTrace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatEngineAsideTest {
    private val id = "accounts/fireworks/models/m"

    private inner class Env(test: TestScope, context: Int = 100_000) {
        val chats = FakeChatRepository()
        val settings = FakeSettings()
        val api = FakeChatApi()
        val web = object : WebTools {
            override suspend fun search(query: String) = listOf(WebResult(WebSource("P", "https://a.fr"), "texte"))
            override suspend fun read(url: String, maxChars: Int) = "page"
        }
        val engine = ChatEngineImpl(
            chats, FakeModelRepository().apply { list.value = listOf(ModelInfo(id, "m", context, false, true)) }, settings,
            ProviderApis(mapOf(Provider.FIREWORKS to api)), test, web = web,
        )
        val chatId = chats.addChat(systemPrompt = "SYS")
        val events = mutableListOf<EngineEvent>()

        init { test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) { engine.events.collect { events += it } } }

        suspend fun seed(vararg turns: Pair<String, String>) {
            for ((q, a) in turns) {
                val parent = chats.getActivePath(chatId).lastOrNull()?.id
                val user = chats.addUserMessage(chatId, parent, q, emptyList())
                val reply = chats.addAssistantPlaceholder(chatId, user.id, id)
                chats.updateStreaming(reply.id, a, null)
                chats.finishMessage(reply.id, app.fwchat.domain.MessageStatus.COMPLETE, "stop", null, null, null, null)
            }
        }
        fun ask(question: String, turns: List<AsideTurn> = emptyList()) = AsideAsk(chatId, id, null, turns, question)
    }

    private fun say(text: String) = flow { emit(StreamEvent.ContentDelta(text)); emit(StreamEvent.Finish("stop")) }

    @Test
    fun theAsideSeesTheChatAndLeavesNoTrace() = runTest {
        val e = Env(this)
        e.seed("Raconte" to "Il était une fois Mira.")
        val before = e.chats.messages.toMap()
        e.api.handler = { say("C'est l'héroïne.") }
        val result = e.engine.aside(e.ask("Qui est Mira ?")).last()
        assertEquals("C'est l'héroïne.", result.text.content)
        assertNull(result.error)
        assertFalse(result.omitted)
        val m = e.api.requests.single().messages
        assertEquals(listOf("SYS", "Raconte", "Il était une fois Mira."), m.dropLast(1).map(ApiMessage::content))
        assertEquals("user", m.last().role)
        assertTrue("hors de la conversation" in m.last().content && m.last().content.endsWith("Qui est Mira ?"))
        assertEquals("rien en base", before, e.chats.messages.toMap())
        assertTrue(e.engine.generatingChats.value.isEmpty() && e.engine.streaming.value.isEmpty())
        assertEquals("memes parametres", e.settings.settings.first().defaultParams, e.api.requests.single().params)

        e.engine.aside(e.ask("Et son âge ?", listOf(AsideTurn("Qui est Mira ?", "C'est l'héroïne."), AsideTurn("ratée", "")))).last()
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), e.api.requests[1].messages.map { it.role })
    }

    @Test
    fun aNewChatNeedsNoHistoryAndIsNotCreated() = runTest {
        val e = Env(this)
        e.api.handler = { say("42") }
        val before = e.chats.chats.toMap()
        assertEquals("42", e.engine.aside(AsideAsk(null, id, "PROMPT", emptyList(), "6x7 ?")).last().text.content)
        assertEquals(listOf("system", "user"), e.api.requests.single().messages.map { it.role })
        assertEquals("PROMPT", e.api.requests.single().messages[0].content)
        assertEquals(before, e.chats.chats.toMap())
    }

    @Test
    fun itRunsBesideTheMainAnswer() = runTest {
        val e = Env(this)
        val gate = CompletableDeferred<Unit>()
        e.api.handler = { r ->
            if ("hors de la conversation" in r.messages.last().content) say("aparté") else flow {
                emit(StreamEvent.ContentDelta("Mira avance"))
                gate.await()
                emit(StreamEvent.ContentDelta(" encore."))
                emit(StreamEvent.Finish("stop"))
            }
        }
        e.engine.send(e.chatId, "Raconte")
        advanceTimeBy(100)
        assertEquals("aparté", e.engine.aside(e.ask("Où va-t-elle ?")).last().text.content)
        assertEquals("le chat continue", setOf(e.chatId), e.engine.generatingChats.value)
        val m = e.api.requests[1].messages
        assertEquals("ni tour assistant inacheve, ni deux tours utilisateur de suite", listOf("system", "user"), m.map { it.role })
        assertTrue(m.last().content.startsWith("Raconte\n\n[Question à part"))
        assertTrue("<reponse_en_cours>\nMira avance\n</reponse_en_cours>" in m.last().content)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("Mira avance encore.", e.chats.messages.values.single { it.role == Role.ASSISTANT }.content)
    }

    @Test
    fun cancellingStopsOnlyTheAside() = runTest {
        val e = Env(this)
        var cancelled = 0
        e.api.handler = { flow { emit(StreamEvent.ContentDelta("x")); try { awaitCancellation() } finally { cancelled++ } } }
        e.engine.send(e.chatId, "Raconte")
        advanceTimeBy(100)
        val seen = mutableListOf<AsideUpdate>()
        val job = launch { e.engine.aside(e.ask("?")).collect { seen += it } }
        advanceTimeBy(100)
        job.cancel()
        advanceTimeBy(100)
        assertEquals(1, cancelled)
        assertEquals("x", seen.last().text.content)
        assertEquals(setOf(e.chatId), e.engine.generatingChats.value)
        e.engine.stop(e.chatId)
        advanceUntilIdle()
    }

    @Test
    fun aFullContextDropsTheOldestTurnsForThisQuestionOnly() = runTest {
        val e = Env(this, context = 8192)
        e.seed(*Array(6) { "q$it" to "$it".repeat(6000) })
        e.api.handler = { say("ok") }
        val result = e.engine.aside(e.ask("?")).last()
        assertTrue(result.omitted)
        val m = e.api.requests.single().messages
        assertEquals("SYS", m[0].content)
        assertEquals("user", m[1].role)
        assertFalse(m.any { it.content == "q0" })
        assertTrue(m.any { it.content == "q5" })
        assertTrue("pas de resume ecrit", e.chats.getCompactions(e.chatId).isEmpty())
    }

    @Test
    fun aRefusalForLengthIsRetriedShorter() = runTest {
        val e = Env(this)
        e.seed("q0" to "a".repeat(5000), "q1" to "b".repeat(5000))
        e.api.handler = { r ->
            if (r.messages.sumOf { it.content.length } > 8000) flow { throw FireworksException.ContextLengthExceeded("trop") } else say("ok")
        }
        val result = e.engine.aside(e.ask("?")).last()
        assertEquals("ok", result.text.content)
        assertTrue(result.omitted)
        assertTrue(e.chats.getCompactions(e.chatId).isEmpty())
    }

    @Test
    fun theSummaryIsPartOfTheContext() = runTest {
        val e = Env(this)
        e.seed("q0" to "a0", "q1" to "a1")
        e.chats.saveCompaction(e.chats.getActivePath(e.chatId)[1].id, CompactionKind.STORY, "RESUME", id)
        e.api.handler = { say("ok") }
        e.engine.aside(e.ask("?")).last()
        val m = e.api.requests.single().messages
        assertTrue("RESUME" in m[1].content && m[1].content.endsWith("q1"))
        assertFalse(m.any { it.content == "a0" })
    }

    @Test
    fun failuresStayInTheSheet() = runTest {
        val e = Env(this)
        e.api.handler = { flow { throw FireworksException.Unauthorized("non") } }
        assertEquals(FireworksException.Unauthorized("non").toUserMessage(), e.engine.aside(e.ask("?")).last().error)
        e.api.handler = { flow { emit(StreamEvent.Finish("stop")) } }
        assertTrue("vide" in e.engine.aside(e.ask("?")).last().error!!)
        advanceUntilIdle()
        assertTrue(e.events.isEmpty())
    }

    @Test
    fun theWebToggleApplies() = runTest {
        val e = Env(this)
        e.settings.setWebSearch(true)
        e.api.handler = { r ->
            if (r.messages.any { it.role == "tool" }) say("vu") else flow {
                emit(StreamEvent.ToolCalls(listOf(ToolCall("c", "web_search", """{"query":"x"}""")))); emit(StreamEvent.Finish("tool_calls"))
            }
        }
        val all = e.engine.aside(e.ask("?")).toList()
        assertEquals(WebTrace(listOf("x"), listOf(WebSource("P", "https://a.fr"))), all.last().web)
        assertEquals("vu", all.last().text.content)
    }
}
