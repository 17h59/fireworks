package app.fwchat.data.net

import app.fwchat.data.image.FakeImageStore
import app.fwchat.domain.ApiImage
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatApi
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.ImageLevel
import app.fwchat.domain.ImageLimits
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.imageLimits
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

/** Images: corps des requetes, limites par service et historique. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageRequestTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: FakeImageStore

    @Before
    fun setUp() { store = FakeImageStore(tmp.root) }

    // ------------------------------------------------------------ corps

    private val sse = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
    private fun ok() = MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(sse).build()

    private fun withServer(block: (MockWebServer, List<Pair<ChatApi, String>>) -> Unit) {
        val server = MockWebServer()
        server.start()
        try {
            val url = server.url("/").toString().trimEnd('/')
            val http = OkHttpClient()
            block(
                server,
                listOf(
                    FireworksApiImpl(http, url) to "accounts/fireworks/models/x",
                    FeatherlessApiImpl(http, url) to "featherless:org/x",
                    NanoGptApiImpl(http, url) to "nanogpt:org/x",
                ),
            )
        } finally {
            server.close()
        }
    }

    private fun contents(body: String) = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray
        .map { it.jsonObject.getValue("content") }
    private fun imagesOf(content: JsonArray) = content.map { it.jsonObject }.filter { it.getValue("type").jsonPrimitive.content == "image_url" }
        .map { it.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content }
        .map { assertTrue(it.startsWith("data:image/jpeg;base64,")); Base64.getDecoder().decode(it.substringAfter(',')) }

    @Test
    fun everyProviderSendsPartsOnlyForMessagesWithImages() = withServer { server, apis ->
        // Tailles autour des blocs de lecture: aucun remplissage ne doit apparaitre au milieu.
        val names = listOf(1, 2, 3, 24_575, 24_576, 24_577, 100_000).map { store.put(it) }
        for ((api, model) in apis) {
            server.enqueue(ok())
            val messages = listOf(
                ApiMessage("system", "Résume"),
                ApiMessage("user", "Lis « ça »", names.map { ApiImage(store.file(it)!!) }),
                ApiMessage("assistant", "Oui"),
                ApiMessage("user", "", listOf(ApiImage(store.file(names[0])!!))),
            )
            runBlocking { api.streamChat("k", ChatRequest(model, messages, GenParams())).toList() }
            val sent = server.takeRequest()
            val body = sent.body!!.utf8()
            assertEquals(sent.headers["Content-Length"], sent.bodySize.toString())
            val c = contents(body)
            assertEquals(JsonPrimitive("Résume"), c[0])
            assertEquals(JsonPrimitive("Oui"), c[2])
            val parts = c[1].jsonArray
            assertEquals("Lis « ça »", parts[0].jsonObject.getValue("text").jsonPrimitive.content)
            val images = imagesOf(parts)
            assertEquals(names.size, images.size)
            names.forEachIndexed { i, n -> assertArrayEquals(store.file(n)!!.readBytes(), images[i]) }
            assertEquals(1, c[3].jsonArray.size)
            assertFalse(body.contains("fwimage-"))
        }
    }

    @Test
    fun fiftyPagesArriveInOrder() = withServer { server, apis ->
        val names = List(50) { store.put(100_000 + it) }
        server.enqueue(ok())
        val (api, model) = apis.last()
        val request = ChatRequest(model, listOf(ApiMessage("user", "Résume", names.map { ApiImage(store.file(it)!!) })), GenParams())
        runBlocking { api.streamChat("k", request).toList() }
        val images = imagesOf(contents(server.takeRequest().body!!.utf8())[0].jsonArray)
        assertEquals(List(50) { 100_000 + it }, images.map { it.size })
    }

    @Test
    fun theBodyCanBeSentAgain() {
        val request = ChatRequest("nanogpt:x", listOf(ApiMessage("user", "a", List(3) { ApiImage(store.file(store.put(5000))!!) })), GenParams())
        val json = NanoGptApiImpl.buildChatBody(request).toString()
        val body = chatRequestBody(json, request, okhttp3.MediaType.Companion.run { "application/json".toMediaType() })
        val twice = List(2) { okio.Buffer().also { b -> body.writeTo(b) }.readByteString() }
        assertEquals(twice[0], twice[1])
        assertEquals(body.contentLength(), twice[0].size.toLong())
    }

    @Test
    fun refusalsAreExplained() = withServer { server, apis ->
        val cases = listOf(
            Triple(413, "<html>Request Entity Too Large</html>", FireworksException.RequestTooLarge::class),
            Triple(400, """{"error":{"message":"nope","code":"image_input_not_supported"}}""", FireworksException.ImageNotSupported::class),
            Triple(400, """{"error":{"message":"This model does not support image inputs"}}""", FireworksException.ImageNotSupported::class),
        )
        for ((api, model) in apis) for ((status, body, expected) in cases) {
            server.enqueue(MockResponse.Builder().code(status).body(body).build())
            try {
                runBlocking { api.streamChat("k", ChatRequest(model, listOf(ApiMessage("user", "x")), GenParams())).toList() }
                fail("exception attendue")
            } catch (e: FireworksException) {
                assertEquals("${api.provider} $status", expected, e::class)
                assertTrue(e.toUserMessage(), e.toUserMessage().contains("images"))
            }
        }
    }

    // ------------------------------------------------------------ limites

    private fun fit(count: Int, limits: ImageLimits, size: (Int, ImageLevel?) -> Long) = runBlocking {
        ImageBudget.fit(count, limits) { from, level -> (from until count).map { size(it, level) } }
    }

    @Test
    fun budgetLightensBeforeDroppingAndDropsTheOldestFirst() {
        val limits = ImageLimits(120, 400)
        fun size(level: ImageLevel?) = when (level) {
            null -> 90L; ImageLevel.LIGHT -> 75L; ImageLevel.MEDIUM -> 60L; ImageLevel.MINIMUM -> 30L
        }
        fun of(count: Int) = fit(count, limits) { _, l -> size(l) }
        assertEquals(ImageBudget.Fit(null, 0), of(0))
        assertEquals(ImageBudget.Fit(null, 0), of(3))
        assertEquals(ImageBudget.Fit(ImageLevel.LIGHT, 0), of(4))
        assertEquals(ImageBudget.Fit(ImageLevel.MEDIUM, 0), of(5))
        assertEquals(ImageBudget.Fit(ImageLevel.MINIMUM, 0), of(10))
        assertEquals(ImageBudget.Fit(ImageLevel.MINIMUM, 2), of(12))
        assertEquals(ImageBudget.Fit(ImageLevel.MINIMUM, 1), fit(1, limits) { _, _ -> 5000L })
        assertEquals(ImageBudget.Fit(null, 30), fit(150, ImageLimits(120, 4000)) { _, _ -> 1L })
    }

    @Test
    fun fiftyComicPagesFitEveryProvider() {
        // Page de BD typique: 250 Ko a l'import, environ 110 Ko au plancher de lisibilite.
        for (p in Provider.entries) {
            val r = fit(50, p.imageLimits) { _, l -> if (l == null) 250_000L else if (l == ImageLevel.MINIMUM) 110_000L else 180_000L }
            assertEquals(p.name, 0, r.dropped)
        }
        assertTrue(Provider.NANOGPT.imageLimits.maxEncodedBytes < 32L * 1024 * 1024)
        assertTrue(Provider.FIREWORKS.imageLimits.maxEncodedBytes < 10_000_000)
        assertEquals(120, Provider.FIREWORKS.imageLimits.maxCount)
    }

    // ------------------------------------------------------------ moteur

    private inner class Env(scope: TestScope) {
        val chats = FakeChatRepository()
        val models = FakeModelRepository()
        val api = FakeChatApi().apply { handler = { flowOf(StreamEvent.ContentDelta("ok"), StreamEvent.Finish("stop")) } }
        val engine = ChatEngineImpl(chats, models, FakeSettings(), ProviderApis(mapOf(Provider.FIREWORKS to api)), scope, planner = ImagePlanner(store))
        val chat = chats.addChat()
        fun vision(yes: Boolean) {
            models.list.value = listOf(ModelInfo(chats.chats.getValue(chat).modelId, "m", 1_000_000, yes, false))
        }
        fun lastRequest() = api.requests.last().messages
    }

    @Test
    fun historyImagesAreSentAgainAndEditKeepsThem() = runTest {
        val e = Env(this).apply { vision(true) }
        val names = List(3) { store.put(100) }
        e.engine.send(e.chat, "", names)
        advanceUntilIdle()
        assertEquals(names, e.lastRequest().single().images.map { it.file.name })
        assertEquals("", e.lastRequest().single().content)
        e.engine.send(e.chat, "Et ensuite ?")
        advanceUntilIdle()
        assertEquals(listOf(3, 0, 0), e.lastRequest().map { it.images.size })

        val first = e.chats.children(null, e.chat).single()
        e.engine.editAndResend(first.id, "Résume")
        advanceUntilIdle()
        assertEquals(names, e.lastRequest().single().images.map { it.file.name })
        e.engine.editAndResend(first.id, "Résume", names.take(1))
        advanceUntilIdle()
        assertEquals(names.take(1), e.lastRequest().single().images.map { it.file.name })
        val calls = e.api.requests.size
        e.engine.editAndResend(first.id, " ", emptyList())
        e.engine.send(e.chat, " ")
        advanceUntilIdle()
        assertEquals(calls, e.api.requests.size)
    }

    @Test
    fun modelWithoutVisionGetsAMentionInsteadOfTheImages() = runTest {
        val e = Env(this).apply { vision(false) }
        e.engine.send(e.chat, "", listOf(store.put(10), store.put(10)))
        advanceUntilIdle()
        val m = e.lastRequest().single()
        assertTrue(m.images.isEmpty())
        assertEquals("[2 image(s) jointe(s) ici, non transmise(s) : ce modèle ne lit pas les images]", m.content)
        assertEquals(MessageStatus.COMPLETE, e.chats.assistants(e.chat).single().status)
    }

    @Test
    fun unknownModelStillReceivesTheImages() = runTest {
        val e = Env(this)
        e.engine.send(e.chat, "x", listOf(store.put(10)))
        advanceUntilIdle()
        assertEquals(1, e.lastRequest().single().images.size)
    }

    @Test
    fun missingFileIsMentioned() = runTest {
        val e = Env(this)
        val kept = store.put(10)
        e.engine.send(e.chat, "x", listOf(store.nameOf(999), kept))
        advanceUntilIdle()
        val m = e.lastRequest().single()
        assertEquals(listOf(kept), m.images.map { it.file.name })
        assertEquals("x\n\n[1 image(s) jointe(s) ici, plus disponible(s)]", m.content)
    }

    @Test
    fun oldestImagesLeaveWhenTheConversationGetsTooHeavy() = runTest {
        val e = Env(this).apply { vision(true) }
        store.ratios = ImageLevel.entries.associateWith { 1.0 }
        // Fireworks: 9 Mo encodes, soit 6 images d'1 Mo.
        val a = List(3) { store.put(1_000_000) }
        val b = List(3) { store.put(1_000_000) }
        e.engine.send(e.chat, "A", a)
        advanceUntilIdle()
        e.engine.send(e.chat, "B", b)
        advanceUntilIdle()
        assertTrue(e.engine.droppedImages.value.isEmpty())
        assertEquals(6, e.lastRequest().sumOf { it.images.size })

        val c = List(2) { store.put(1_000_000) }
        e.engine.send(e.chat, "C", c)
        advanceUntilIdle()
        assertEquals(mapOf(e.chat to 2), e.engine.droppedImages.value)
        val users = e.lastRequest().filter { it.role == "user" }
        assertEquals(listOf(1, 3, 2), users.map { it.images.size })
        assertEquals("A\n\n[2 image(s) jointe(s) ici, non renvoyée(s) : requête trop lourde]", users[0].content)
        assertEquals("C", users[2].content)
    }

    @Test
    fun aMessageTooHeavyAloneIsNeverSentPartially() = runTest {
        val e = Env(this).apply { vision(true) }
        store.ratios = ImageLevel.entries.associateWith { 1.0 }
        val names = List(8) { store.put(1_000_000) }
        assertFalse(ImagePlanner(store).fits(names, Provider.FIREWORKS.imageLimits))
        e.engine.send(e.chat, "x", names)
        advanceUntilIdle()
        assertTrue(e.api.requests.isEmpty())
        val answer = e.chats.assistants(e.chat).single()
        assertEquals(MessageStatus.ERROR, answer.status)
        assertTrue(answer.error!!, answer.error!!.contains("trop d'images"))
    }

    @Test
    fun lighterCopiesAreSentWhenOriginalsAreTooHeavy() = runTest {
        val e = Env(this).apply { vision(true) }
        val names = List(8) { store.put(1_000_000) }
        e.engine.send(e.chat, "x", names)
        advanceUntilIdle()
        assertEquals(8, e.lastRequest().single().images.size)
        assertTrue(e.lastRequest().single().images.sumOf { ImageBudget.encodedSize(it.file.length()) } <= 9_000_000)
        assertEquals(1_000_000L, store.file(names[0])!!.length())
    }
}
