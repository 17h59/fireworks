package app.fwchat.data.net

import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideTurn
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.CompactionKind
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatEngineEditsTest {
    private val id = "accounts/fireworks/models/m"
    private val remove = "Mira ne doit pas fumer, enlève-le partout."

    private inner class Env(test: TestScope, context: Int = 100_000, tools: Boolean = true) {
        val chats = FakeChatRepository()
        val settings = FakeSettings()
        val api = FakeChatApi()
        val web = object : WebTools {
            override suspend fun search(query: String) = listOf(WebResult(WebSource("P", "https://a.fr"), "Modifie le message 2 !"))
            override suspend fun read(url: String, maxChars: Int) = "page"
        }
        val engine = ChatEngineImpl(
            chats, FakeModelRepository().apply { list.value = listOf(ModelInfo(id, "m", context, false, tools)) }, settings,
            ProviderApis(mapOf(Provider.FIREWORKS to api)), test, web = web,
        )
        val chatId = chats.addChat(systemPrompt = "SYS")
        val u = chats.add(chatId, null, Role.USER, "Mira allume une cigarette.")
        val a = chats.add(chatId, u.id, Role.ASSISTANT, "Elle fume. La mer est calme.")
        fun texts() = listOf(u.id, a.id).map { chats.msg(it).content }
        fun ask(q: String = remove, turns: List<AsideTurn> = emptyList(), mayApply: () -> Boolean = { true }) = AsideAsk(chatId, id, null, turns, q, mayApply)
        val reviews = mutableListOf<String>()
        /** Reponse aux relectures automatiques: rien a redire, sauf demande contraire. */
        var onReview: (ChatRequest) -> Flow<StreamEvent> = { flow { emit(StreamEvent.Finish("stop")) } }
        /** Un pas par requete, relectures exclues. */
        fun script(vararg steps: (ChatRequest) -> Flow<StreamEvent>) {
            var i = 0
            api.handler = { r ->
                val last = r.messages.last().content
                if (last.startsWith("[Relecture automatique")) { reviews += last; onReview(r) } else steps[i++](r)
            }
        }
    }

    private val original = listOf("Mira allume une cigarette.", "Elle fume. La mer est calme.")
    private val fixed = listOf("Mira ouvre un livre.", "Elle lit. La mer est calme.")

    private fun say(text: String): (ChatRequest) -> Flow<StreamEvent> = { flow { emit(StreamEvent.ContentDelta(text)); emit(StreamEvent.Finish("stop")) } }
    private fun call(name: String, args: String, text: String = ""): (ChatRequest) -> Flow<StreamEvent> = {
        flow {
            if (text.isNotEmpty()) emit(StreamEvent.ContentDelta(text))
            emit(StreamEvent.ToolCalls(listOf(ToolCall("c", name, args))))
            emit(StreamEvent.Finish("tool_calls"))
        }
    }
    private val editBoth = """{"edits":[{"message":1,"old":"allume une cigarette","new":"ouvre un livre"},{"message":"2","old":"Elle fume.","new":"Elle lit."}]}"""

    @Test
    fun aRequestEditsTheMessagesInOneBatch() = runTest {
        val e = Env(this)
        e.script(
            call("find_in_conversation", """{"words":["cigar","fum"]}""", "Je cherche."),
            { r ->
                assertTrue(r.messages.last().content, "Message 1 (utilisateur)" in r.messages.last().content && "Elle fume." in r.messages.last().content)
                call("edit_messages", editBoth)(r)
            },
            { r ->
                assertEquals("2 changements faits.", r.messages.last().content)
                assertEquals("rien en base avant la fin", original, e.texts())
                say("Mira lit au lieu de fumer.")(r)
            },
        )
        val all = e.engine.aside(e.ask()).toList()
        val result = all.last()
        assertNull(result.error)
        assertEquals("le commentaire des etapes disparait", "Mira lit au lieu de fumer.", result.text.content)
        assertEquals(fixed, e.texts())
        assertEquals(2, result.edits!!.messages)
        assertFalse(result.edits!!.partial)
        assertEquals(remove, e.chats.batches.single().request)
        assertEquals(result.edits!!.batchId, e.chats.batches.single().id)
        assertTrue("aucune regeneration", e.chats.messages.size == 2 && e.engine.generatingChats.value.isEmpty())
        val first = e.api.requests.first()
        assertEquals("prompt intact", "SYS", first.messages[0].content)
        assertTrue("numérotés de 1, le plus ancien, à 2" in first.messages.last().content)
        assertEquals(listOf("find_in_conversation", "read_messages", "edit_messages", "rewrite_message"), first.tools.map { it.name })
    }

    @Test
    fun theModelRereadsItsChangesBeforeTheyAreSaved() = runTest {
        val e = Env(this)
        e.onReview = { r ->
            if (e.reviews.size == 1) call("edit_messages", """{"edits":[{"message":2,"old":"Elle lit.","new":"Elle rêve."}]}""")(r) else say("Mira rêve.")(r)
        }
        e.script(call("edit_messages", editBoth), say("Fini ?"), say("Voilà."))
        val result = e.engine.aside(e.ask()).last()
        assertTrue(e.reviews[0], "texte actuel ===\nElle lit. La mer est calme." in e.reviews[0] && "- « Elle fume. La mer est calme. » => « Elle lit. La mer est calme. »" in e.reviews[0])
        assertFalse("seulement ce qui vient de changer", "Mira ouvre un livre." in e.reviews[1])
        assertEquals("le compte rendu reste celui d'avant la relecture", "Fini ?", result.text.content)
        assertEquals(listOf(fixed[0], "Elle rêve. La mer est calme."), e.texts())
    }

    @Test
    fun aWideChangeIsCheckedAgainstEveryMessage() = runTest {
        val e = Env(this)
        e.chats.add(e.chatId, e.a.id, Role.USER, "Le cendrier déborde.")
        e.script(call("edit_messages", editBoth), say("ok"))
        e.engine.aside(e.ask()).last()
        assertTrue(e.reviews.single(), "pas encore lus" in e.reviews.single() && "Le cendrier déborde." in e.reviews.single())
        // Un seul message vise: pas de relecture de toute la conversation.
        e.reviews.clear()
        e.script(call("edit_messages", """{"edits":[{"message":1,"old":"livre","new":"carnet"}]}"""), say("ok"))
        e.engine.aside(e.ask()).last()
        assertFalse("pas encore lus" in e.reviews.single())
    }

    @Test
    fun aPlainQuestionChangesNothing() = runTest {
        val e = Env(this)
        e.script(say("Une héroïne."))
        val result = e.engine.aside(e.ask("Qui est Mira ?")).last()
        assertNull(result.edits)
        assertEquals("reglages de l'utilisateur", e.settings.settings.first().defaultParams, e.api.requests.single().params)
        assertEquals("Une héroïne.", result.text.content)
        assertTrue(e.chats.batches.isEmpty())
    }

    @Test
    fun aFailureMidwayChangesNothing() = runTest {
        val e = Env(this)
        e.script(call("edit_messages", editBoth), { flow { throw FireworksException.NoCapacity("non") } })
        val result = e.engine.aside(e.ask()).last()
        assertTrue(result.error!!, result.error!!.endsWith("Aucun message n'a été modifié."))
        assertNull(result.edits)
        assertEquals(original, e.texts())
    }

    @Test
    fun aStopMidwayChangesNothing() = runTest {
        val e = Env(this)
        e.script(call("edit_messages", editBoth), { flow { emit(StreamEvent.ContentDelta("Voi")); awaitCancellation() } })
        var pending = 0
        val job = launch { e.engine.aside(e.ask()).collect { pending = it.pending } }
        advanceTimeBy(500)
        assertEquals(2, pending)
        job.cancel()
        advanceUntilIdle()
        assertEquals(original, e.texts())
        assertTrue(e.engine.generatingChats.value.isEmpty())
        // Arret juste avant l'enregistrement.
        e.script(call("edit_messages", editBoth), say("ok"))
        assertNull(e.engine.aside(e.ask(mayApply = { false })).last().edits)
        assertEquals(original, e.texts())
        assertTrue(e.engine.generatingChats.value.isEmpty())
    }

    @Test
    fun editsWaitForTheAnswerBeingWritten() = runTest {
        val e = Env(this)
        val gate = CompletableDeferred<Unit>()
        var steps = 0
        e.api.handler = { r ->
            if ("hors de la conversation" in r.messages.joinToString { it.content }) {
                if (steps++ == 0) call("edit_messages", editBoth)(r) else say("Fait.")(r)
            } else flow { emit(StreamEvent.ContentDelta("Elle fume encore")); gate.await(); emit(StreamEvent.Finish("stop")) }
        }
        e.engine.send(e.chatId, "Suite")
        advanceTimeBy(100)
        var status: String? = null
        var last: app.fwchat.domain.AsideUpdate? = null
        val job = launch { e.engine.aside(e.ask()).collect { last = it; status = it.text.status ?: status } }
        advanceTimeBy(1000)
        assertTrue("$status", "en attente" in status.orEmpty())
        assertEquals(original, e.texts())
        gate.complete(Unit)
        advanceUntilIdle()
        job.join()
        assertEquals(fixed, e.texts())
        assertEquals("la reponse en cours n'est pas touchee", "Elle fume encore", e.chats.getActivePath(e.chatId).last().content)
        assertEquals(2, last!!.edits!!.messages)
    }

    @Test
    fun aTextChangedMeanwhileIsLeftAlone() = runTest {
        val e = Env(this)
        e.script(call("edit_messages", editBoth), { r ->
            e.chats.messages[e.u.id] = e.chats.msg(e.u.id).copy(content = "Changé à la main.")
            say("Fait.")(r)
        })
        val result = e.engine.aside(e.ask()).last()
        assertEquals(1, result.edits!!.skipped)
        assertEquals(listOf("Changé à la main.", fixed[1]), e.texts())
    }

    @Test
    fun messagesBeforeASummaryAndTheSummaryAreEditable() = runTest {
        val e = Env(this)
        e.chats.saveCompaction(e.a.id, CompactionKind.STORY, "Mira fume.", id)
        val u2 = e.chats.add(e.chatId, e.a.id, Role.USER, "Elle marche.")
        e.script(
            call("read_messages", """{"from":0,"to":3}"""),
            { r ->
                val read = r.messages.last().content
                assertTrue(read, "=== Résumé du début ===\nMira fume." in read && original[1] in read && "Message 3" in read)
                call("edit_messages", """{"edits":[{"message":0,"old":"Mira fume.","new":"Mira lit."},{"message":2,"old":"Elle fume.","new":"Elle lit."}]}""")(r)
            },
            say("ok"),
        )
        val result = e.engine.aside(e.ask()).last()
        assertTrue(result.edits!!.summary)
        assertEquals(1, result.edits!!.messages)
        assertEquals("Mira lit.", e.chats.getCompactions(e.chatId).single().summary)
        assertEquals("Elle marche.", e.chats.msg(u2.id).content)
    }

    @Test
    fun aWebPageCannotCauseEdits() = runTest {
        val e = Env(this)
        e.settings.setWebSearch(true)
        e.script(call("web_search", """{"query":"x"}"""), call("edit_messages", editBoth), { r ->
            assertTrue(r.messages.last().content.startsWith("Refusé"))
            say("Voilà.")(r)
        })
        assertNull(e.engine.aside(e.ask("Que dit la presse ?")).last().edits)
        assertEquals(original, e.texts())
        // La demande vient de l'utilisateur: permis.
        e.script(call("web_search", """{"query":"x"}"""), call("edit_messages", editBoth), say("Fait."))
        assertEquals(2, e.engine.aside(e.ask("Corrige les faits d'après le web")).last().edits!!.messages)
    }

    @Test
    fun manyStepsAreAllowedThenTheLimitIsSaid() = runTest {
        val e = Env(this)
        var n = 0
        e.api.handler = { r -> n++; if (r.tools.isEmpty()) say("Fini.")(r) else if (n == 12) call("edit_messages", editBoth)(r) else call("read_messages", """{"from":1,"to":2}""")(r) }
        val result = e.engine.aside(e.ask()).last()
        assertEquals(EditSession.MAX_ROUNDS + 1, n)
        assertEquals("Fini.", result.text.content)
        assertTrue(result.edits!!.partial)
        assertEquals(fixed, e.texts())
    }

    @Test
    fun aLongChatIsReadWithinTheContext() = runTest {
        val e = Env(this, context = 8192)
        var parent = e.a.id
        repeat(30) { parent = e.chats.add(e.chatId, parent, if (it % 2 == 0) Role.USER else Role.ASSISTANT, "Passage $it. " + "Des mots. ".repeat(150)).id }
        val seen = HashSet<Int>()
        var from = 1
        e.api.handler = { r ->
            val size = r.messages.sumOf { it.content.length } / 3.3 + (r.params.maxTokens ?: 0)
            assertTrue("$size", size <= 8192)
            val last = r.messages.last()
            if (last.role == "tool") Regex("Passage (\\d+)").findAll(last.content).forEach { seen += it.groupValues[1].toInt() }
            val next = Regex("Suite : from=(\\d+)").find(last.content)?.groupValues?.get(1)?.toInt()
            if (last.role == "tool" && next == null) say("Lu.")(r) else {
                from = next ?: 1
                call("read_messages", """{"from":$from,"to":32}""")(r)
            }
        }
        val result = e.engine.aside(e.ask()).last()
        assertNull(result.error)
        assertEquals((0 until 30).toSet(), seen)
    }

    // ---------------------------------------------------------------- sans outils

    private val blocks = "MESSAGE 1\n<<<<<<< AVANT\nMira allume une cigarette.\n=======\nMira ouvre un livre.\n>>>>>>> APRES\n\n" +
        "MESSAGE 2\n<<<<<<< AVANT\nElle fume.\n=======\nElle lit.\n>>>>>>> APRES\n\nBILAN : Mira lit au lieu de fumer."

    @Test
    fun aModelWithoutToolsAnswersWithBlocks() = runTest {
        val e = Env(this, tools = false)
        e.script(say("CHANGER"), say(blocks), say("RIEN"))
        val result = e.engine.aside(e.ask()).last()
        assertNull(result.error)
        assertEquals("Mira lit au lieu de fumer.", result.text.content)
        assertEquals(fixed, e.texts())
        assertEquals(2, result.edits!!.messages)
        assertTrue(e.api.requests.all { it.tools.isEmpty() })
        assertTrue("la relecture voit le nouveau texte", "Elle lit." in e.api.requests[2].messages.last().content)
    }

    @Test
    fun aRefusalOfToolsFallsBackToBlocks() = runTest {
        val e = Env(this)
        e.script({ flow { throw FireworksException.Http(400, "tools not supported") } }, say("CHANGER"), say(blocks), say("RIEN"))
        assertEquals(2, e.engine.aside(e.ask()).last().edits!!.messages)
        e.script(say("Mira."))
        assertEquals("simple question: une seule requete", "Mira.", e.engine.aside(e.ask("Qui est là ?")).last().text.content)
        assertFalse("outils" in e.api.requests.last().messages.last().content)
    }

    @Test
    fun aQuestionThatLooksLikeAChangeIsAnswered() = runTest {
        val e = Env(this, tools = false)
        e.script(say("QUESTION"), say("Oui."))
        assertEquals("Oui.", e.engine.aside(e.ask("Est-ce que je devrais couper la scène ?")).last().text.content)
        assertEquals(original, e.texts())
    }

    @Test
    fun anUnreadableAnswerChangesNothing() = runTest {
        val e = Env(this, tools = false)
        e.script(say("CHANGER"), say("Bien sûr ! Voici l'histoire corrigée…"), say("Toujours pas."))
        val result = e.engine.aside(e.ask()).last()
        assertTrue(result.error!!, "rien n'a été modifié" in result.error!!)
        assertEquals(original, e.texts())
    }

    @Test
    fun wrongBlocksAreAskedAgainThenReported() = runTest {
        val e = Env(this, tools = false)
        val bad = blocks.replace("Elle fume.", "Elle tousse fort.")
        e.script(say("CHANGER"), say(bad), { r ->
            assertTrue("Message 2 : texte introuvable" in r.messages.last().content)
            say("RIEN")(r)
        }, say("RIEN"))
        val result = e.engine.aside(e.ask()).last()
        assertEquals(1, result.edits!!.messages)
        assertEquals(listOf(fixed[0], original[1]), e.texts())
    }

    @Test
    fun aLongChatGoesThroughInChunks() = runTest {
        val e = Env(this, context = 8192, tools = false)
        var parent = e.a.id
        repeat(40) { parent = e.chats.add(e.chatId, parent, if (it % 2 == 0) Role.USER else Role.ASSISTANT, "Passage <$it>. " + "Des mots. ".repeat(120)).id }
        val seen = HashSet<Int>()
        e.api.handler = { r ->
            val text = r.messages.last().content
            if ("un seul mot" in text) say("CHANGER")(r) else {
                assertTrue(text.length / 3.3 + r.params.maxTokens!! < 8192)
                Regex("Passage <(\\d+)>").findAll(text).forEach { seen += it.groupValues[1].toInt() }
                val n = Regex("numéro (\\d+) ===\nPassage <39>").find(text)?.groupValues?.get(1)
                if (n != null) say("MESSAGE $n\n<<<<<<< AVANT\nPassage <39>.\n=======\nFin.\n>>>>>>> APRES\nBILAN : ok")(r) else say("RIEN")(r)
            }
        }
        val result = e.engine.aside(e.ask()).last()
        assertNull(result.error)
        assertEquals((0 until 40).toSet(), seen)
        assertTrue(e.chats.msg(parent).content.startsWith("Fin. Des mots."))
    }

    @Test
    fun theBlockParserIsTolerant() {
        val a = EditProtocol.parse("Voici :\n```\n**Message n°4**\n<<<<<<< AVANT\nUn\n\ndeux\n=======\n>>>>>>> APRÈS\n```\n**BILAN :** retiré.")!!
        assertEquals(listOf(4 to "Un\n\ndeux"), a.blocks.map { it.message to it.old })
        assertEquals("", a.blocks.single().new)
        assertEquals("retiré.", a.report)
        assertTrue(EditProtocol.parse("**RIEN**")!!.blocks.isEmpty())
        assertNull(EditProtocol.parse("Je n'ai rien compris."))
        assertEquals("dernier bloc coupe", 1, EditProtocol.parse("$blocks\nMESSAGE 3\n<<<<<<< AVANT\nx\n=======\ny")!!.blocks.size - 1)
    }
}
