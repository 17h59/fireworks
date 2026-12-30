package app.fwchat.data.net

import app.fwchat.domain.ChatRequest
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.CompactionProgress
import app.fwchat.domain.EngineEvent
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.Role
import app.fwchat.domain.StreamEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatEngineCompactionTest {
    private val model = "accounts/fireworks/models/m"

    private inner class Env(val test: TestScope, context: Int) {
        val chats = FakeChatRepository()
        val models = FakeModelRepository().apply { list.value = listOf(ModelInfo(model, "m", context, false, false)) }
        val settings = FakeSettings()
        val api = FakeChatApi()
        val engine = ChatEngineImpl(chats, models, settings, ProviderApis(mapOf(Provider.FIREWORKS to api)), test)
        val events = mutableListOf<EngineEvent>()
        val chatId = chats.addChat(systemPrompt = "SYS")
        /** Requetes de resume, reconnues a leur message systeme. */
        val summaries get() = api.requests.filter { it.isSummary() }
        val answers get() = api.requests.filterNot { it.isSummary() }

        init {
            test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) { engine.events.collect { events += it } }
            api.handler = { if (it.isSummary()) say(SUMMARY) else say("suite") }
        }

        /** Echanges de [chars] caracteres par message. */
        fun fill(turns: Int, chars: Int) {
            var parent: String? = null
            repeat(turns) {
                parent = chats.add(chatId, parent, Role.USER, "u$it ".padEnd(chars, 'x')).id
                parent = chats.add(chatId, parent, Role.ASSISTANT, "a$it ".padEnd(chars, 'y')).id
            }
        }
        fun errors() = events.filterIsInstance<EngineEvent.Error>().map { it.message }
        fun last() = chats.messages.values.last()
        fun anchors() = chats.compactions.of(chatId).map { chats.msg(it.anchorMessageId).content.take(2) }
    }

    private fun TestScope.env(context: Int = 100_000) = Env(this, context)
    private fun ChatRequest.isSummary() = messages.first().content.startsWith("Tu es l'archiviste")
    private fun say(text: String, finish: String = "stop"): Flow<StreamEvent> = flow {
        emit(StreamEvent.ContentDelta(text)); emit(StreamEvent.Finish(finish))
    }

    /** Messages a resumer, sans l'extrait <juste_avant> qui repete la fin des precedents. */
    private fun ChatRequest.toSummarise() = messages[1].content.substringAfter("<conversation>\n")

    private companion object {
        const val SUMMARY = "TYPE: HISTOIRE\n## Trame\nMira ment.\n\n## Style\nBref."
    }

    @Test
    fun manualCompactionSummarisesTheStartAndLeavesMessagesAlone() = runTest {
        val e = env()
        e.fill(5, 400)
        val before = e.chats.messages.toMap()
        e.engine.compact(e.chatId)
        advanceUntilIdle()

        val c = e.chats.compactions.of(e.chatId).single()
        assertEquals(CompactionKind.STORY, c.kind)
        assertEquals("## Trame\nMira ment.\n\n## Style\nBref.", c.summary)
        assertEquals(listOf("a2"), e.anchors())
        assertEquals(before, e.chats.messages.toMap())
        val request = e.summaries.single()
        assertEquals(listOf("system", "user"), request.messages.map { it.role })
        assertTrue("SYS en reference", "<prompt_systeme>\nSYS\n" in request.messages[1].content)
        assertTrue("u0 " in request.messages[1].content && "a2 " in request.messages[1].content)
        assertFalse("echanges gardes", "u3 " in request.messages[1].content)
        assertTrue(e.engine.compacting.value.isEmpty())
        assertTrue(e.engine.generatingChats.value.isEmpty())

        e.engine.send(e.chatId, "Et alors ?")
        advanceUntilIdle()
        val sent = e.answers.single().messages
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), sent.map { it.role })
        assertEquals("SYS", sent[0].content)
        assertTrue("Mira ment." in sent[1].content && sent[1].content.trimEnd('x').endsWith("u3 "))
        assertTrue(sent[2].content.startsWith("a3 "))
        assertEquals("Et alors ?", sent[5].content)
    }

    @Test
    fun recompactionMergesThePreviousSummary() = runTest {
        val e = env()
        e.fill(4, 400)
        e.engine.compact(e.chatId, CompactionKind.STORY)
        advanceUntilIdle()
        repeat(2) { e.engine.send(e.chatId, "n$it".padEnd(400, 'n')); advanceUntilIdle() }
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        val second = e.summaries[1].messages[1].content
        assertTrue("<resume_precedent>\n## Trame\nMira ment." in second)
        assertFalse("deja resume", "u0 " in second)
        assertTrue("u2 " in second && "a3 " in second)
        assertTrue("fin deja resumee, pour les pronoms", "a1 " in second.substringAfter("<juste_avant>").substringBefore("</juste_avant>"))
        assertFalse("a1 " in e.summaries[1].toSummarise())
        assertFalse("le type est garde", "TYPE:" in e.summaries[1].messages[0].content)
        assertEquals(2, e.chats.compactions.of(e.chatId).size)
    }

    @Test
    fun redoStartsAgainFromTheOriginalMessages() = runTest {
        val e = env()
        e.fill(5, 400)
        e.engine.compact(e.chatId, CompactionKind.DISCUSSION)
        advanceUntilIdle()
        e.engine.compact(e.chatId, CompactionKind.STORY, redo = true)
        advanceUntilIdle()
        assertFalse("<resume_precedent>\n" in e.summaries[1].messages[1].content)
        assertTrue("u0 " in e.summaries[1].messages[1].content)
        assertEquals(CompactionKind.STORY, e.chats.compactions.of(e.chatId).single().kind)
    }

    @Test
    fun aStaleSummaryIsNotReusedAsABase() = runTest {
        val e = env()
        e.fill(6, 400)
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        val first = e.chats.messages.values.first()
        e.chats.messages[first.id] = first.copy(content = "corrige ".padEnd(400, 'c'), edited = true, updatedAt = 1_000_000)
        e.engine.send(e.chatId, "n".repeat(400))
        advanceUntilIdle()
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        val redo = e.summaries[1].messages[1].content
        assertTrue("corrige " in redo)
        assertFalse("<resume_precedent>\n" in redo)
    }

    @Test
    fun failuresKeepTheOldStateAndSayWhy() = runTest {
        val cases = listOf<Pair<(ChatRequest) -> Flow<StreamEvent>, String>>(
            { _: ChatRequest -> say("") } to "vide",
            { _: ChatRequest -> say(SUMMARY, "length") } to "coupé",
            { _: ChatRequest -> say("Désolé, je ne peux pas.") } to "exploitable",
            { _: ChatRequest -> flow<StreamEvent> { throw FireworksException.NoCapacity("x") } } to "Capacité",
        )
        for ((handler, word) in cases) {
            val e = env()
            e.fill(5, 400)
            e.api.handler = handler
            e.engine.compact(e.chatId)
            advanceUntilIdle()
            assertTrue(word, e.chats.compactions.of(e.chatId).isEmpty())
            assertTrue("$word: ${e.errors()}", word in e.errors().single())
            assertTrue(e.engine.generatingChats.value.isEmpty() && e.engine.compacting.value.isEmpty())
        }
    }

    @Test
    fun nothingToCompactIsSaid() = runTest {
        val e = env()
        e.fill(2, 400)
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        assertTrue(e.api.requests.isEmpty())
        assertTrue("deux derniers" in e.errors().single())
    }

    @Test
    fun stopCancelsAndTheChatIsBusyMeanwhile() = runTest {
        val e = env()
        e.fill(5, 400)
        e.api.handler = { flow { emit(StreamEvent.ContentDelta("## a")); awaitCancellation() } }
        e.engine.compact(e.chatId)
        runCurrent()
        assertEquals(mapOf(e.chatId to CompactionProgress(0, 1)), e.engine.compacting.value)
        assertEquals(setOf(e.chatId), e.engine.generatingChats.value)
        e.engine.send(e.chatId, "pendant")
        runCurrent()
        assertEquals("aucune generation concurrente", 10, e.chats.messages.size)
        e.engine.stop(e.chatId)
        advanceUntilIdle()
        assertTrue(e.chats.compactions.of(e.chatId).isEmpty())
        assertTrue(e.engine.compacting.value.isEmpty() && e.engine.generatingChats.value.isEmpty())
    }

    @Test
    fun aHistoryLongerThanTheContextIsSummarisedInSteps() = runTest {
        val e = env(context = 8192)
        e.fill(12, 6000)
        val seen = mutableListOf<CompactionProgress>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { e.engine.compacting.collect { m -> m[e.chatId]?.let { seen += it } } }
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        assertTrue(e.summaries.size > 2)
        val all = e.summaries.joinToString("") { it.toSummarise() }
        for (i in 0 until 10) assertEquals("u$i", 1, Regex("u$i x").findAll(all).count())
        assertTrue("chaque etape reprend la precedente", e.summaries.drop(1).all { "<resume_precedent>\n## Trame" in it.messages[1].content })
        for (r in e.summaries) {
            val chars = r.messages.sumOf { it.content.length }
            assertTrue(chars / 3.3 + r.params.maxTokens!! < 8192)
        }
        assertTrue("$seen", seen.last().done == e.summaries.size - 1 && seen.last().total == e.summaries.size)
        assertEquals(1, e.chats.compactions.of(e.chatId).size)
    }

    @Test
    fun oneGiantMessageIsCutIntoSteps() = runTest {
        val e = env(context = 8192)
        val u = e.chats.add(e.chatId, null, Role.USER, (1..4000).joinToString("\n") { "ligne $it" })
        var parent = e.chats.add(e.chatId, u.id, Role.ASSISTANT, "ok").id
        repeat(2) {
            parent = e.chats.add(e.chatId, parent, Role.USER, "q").id
            parent = e.chats.add(e.chatId, parent, Role.ASSISTANT, "r").id
        }
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        val all = e.summaries.joinToString("\n") { it.toSummarise() }
        for (i in listOf(1, 999, 2000, 3999, 4000)) assertEquals(1, Regex("(?m)^ligne $i$").findAll(all).count())
    }

    @Test
    fun aRequestThatNoLongerFitsIsCompactedThenSentOnItsOwn() = runTest {
        val e = env(context = 8192)
        e.fill(6, 4000)
        e.engine.send(e.chatId, "nouveau")
        advanceUntilIdle()
        assertTrue(e.summaries.isNotEmpty())
        val sent = e.answers.single()
        assertEquals("nouveau", sent.messages.last().content.lines().last())
        assertTrue("Mira ment." in sent.messages[1].content)
        assertEquals("suite", e.last().content)
        assertEquals(MessageStatus.COMPLETE, e.last().status)
        assertTrue(e.errors().isEmpty())
    }

    @Test
    fun theDefaultMaxTokensDoesNotTriggerACompactionOn32k() = runTest {
        val e = env(context = 32_768)
        e.settings.setDefaultParams(GenParams(maxTokens = 16_384))
        e.fill(6, 5000) // environ 18k tokens
        e.engine.send(e.chatId, "nouveau")
        advanceUntilIdle()
        assertTrue(e.summaries.isEmpty())
        assertTrue(e.answers.single().params.maxTokens!! in 10_000..15_000)
    }

    @Test
    fun aServerRefusalCompactsOnceThenResends() = runTest {
        val e = env(context = 0) // contexte inconnu
        e.fill(5, 4000)
        var refusals = 0
        e.api.handler = { r ->
            when {
                r.isSummary() -> say(SUMMARY)
                refusals++ == 0 -> flow { throw FireworksException.ContextLengthExceeded("context length exceeded") }
                else -> say("suite")
            }
        }
        e.engine.send(e.chatId, "nouveau")
        advanceUntilIdle()
        assertEquals(2, e.answers.size)
        assertEquals("suite", e.last().content)
        assertEquals(1, e.chats.compactions.of(e.chatId).size)
        assertTrue(e.errors().isEmpty())
    }

    @Test
    fun aRefusalCausedByMaxTokensOnlyIsResentSmaller() = runTest {
        val e = env(context = 0)
        e.settings.setDefaultParams(GenParams(maxTokens = 16_384))
        e.fill(3, 400)
        e.api.handler = { r ->
            if (r.params.maxTokens!! > 15_900) flow { throw FireworksException.ContextLengthExceeded("maximum context length is 16384 tokens") } else say("suite")
        }
        e.engine.send(e.chatId, "nouveau")
        advanceUntilIdle()
        assertTrue(e.summaries.isEmpty())
        assertEquals("suite", e.last().content)
    }

    @Test
    fun repeatedRefusalsDoNotLoopAndKeepTheMessage() = runTest {
        val e = env(context = 0)
        e.fill(5, 4000)
        e.api.handler = { r -> if (r.isSummary()) say(SUMMARY) else flow { throw FireworksException.ContextLengthExceeded("context length exceeded") } }
        e.engine.send(e.chatId, "nouveau")
        advanceUntilIdle()
        assertEquals(2, e.answers.size)
        assertEquals(MessageStatus.ERROR, e.last().status)
        assertTrue(e.chats.messages.values.any { it.role == Role.USER && it.content == "nouveau" })
    }

    @Test
    fun aMessageTooLongAloneIsExplained() = runTest {
        val e = env(context = 4096)
        e.api.handler = { flow { throw FireworksException.ContextLengthExceeded("maximum context length is 4096 tokens") } }
        e.engine.send(e.chatId, "x".repeat(40_000))
        advanceUntilIdle()
        assertTrue(e.last().error!!, "trop long à lui seul" in e.last().error!!)
        assertTrue(e.summaries.isEmpty())
    }

    @Test
    fun aFailedForcedCompactionIsReportedOnTheAnswer() = runTest {
        val e = env(context = 8192)
        e.fill(6, 6000)
        e.api.handler = { say("non") }
        e.engine.send(e.chatId, "nouveau")
        advanceUntilIdle()
        assertEquals(MessageStatus.ERROR, e.last().status)
        assertTrue("exploitable" in e.last().error!!)
        assertTrue(e.answers.isEmpty())
    }

    @Test
    fun autoCompactionIsOffByDefaultAndActsAt80PercentWhenOn() = runTest {
        for (on in listOf(false, true)) {
            val e = env(context = 32_768)
            if (on) e.settings.setAutoCompact(true)
            e.fill(5, 4000)
            e.api.handler = { r ->
                if (r.isSummary()) say(SUMMARY) else flow {
                    emit(StreamEvent.ContentDelta("suite")); emit(StreamEvent.Usage(27_000, 20, null)); emit(StreamEvent.Finish("stop"))
                }
            }
            e.engine.send(e.chatId, "nouveau")
            advanceUntilIdle()
            assertEquals("$on", if (on) 1 else 0, e.chats.compactions.of(e.chatId).size)
            assertEquals("suite", e.last().content)
        }
    }

    @Test
    fun branchesBeforeTheAnchorIgnoreTheSummary() = runTest {
        val e = env()
        e.fill(5, 400)
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        val early = e.chats.messages.values.first { it.content.startsWith("a1") }
        e.engine.regenerate(early.id)
        advanceUntilIdle()
        val sent = e.answers.single().messages
        assertEquals(4, sent.size)
        assertTrue(sent[1].content.startsWith("u0 "))
    }

    @Test
    fun reasoningSettingRefusedByTheModelIsDropped() = runTest {
        val e = env()
        e.fill(5, 400)
        e.api.handler = { r -> if (r.params.reasoningEffort != null) flow { throw FireworksException.Http(400, "reasoning") } else say(SUMMARY) }
        e.engine.compact(e.chatId)
        advanceUntilIdle()
        assertEquals(1, e.chats.compactions.of(e.chatId).size)
        assertNull(e.summaries.last().params.reasoningEffort)
    }
}
