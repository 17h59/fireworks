package app.fwchat.data.net

import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.StreamEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Test contre la vraie API NanoGPT. Ignoré sans la variable d'environnement NANOGPT_API_KEY (NANOGPT_BASE_URL permet
 * de changer d'hôte). La clé et les données du compte ne sont jamais écrites ni affichées.
 */
class LiveNanoGptTest {
    private lateinit var key: String
    private val api = NanoGptApiImpl(OkHttpClient(), System.getenv("NANOGPT_BASE_URL") ?: NanoGptApiImpl.DEFAULT_BASE_URL)

    @Before
    fun setUp() {
        val k = System.getenv("NANOGPT_API_KEY")
        assumeTrue("NANOGPT_API_KEY absente: test live ignoré", !k.isNullOrBlank())
        key = k!!
    }

    @Test
    fun publicListIsParsed() = runBlocking {
        val models = api.listModels(key)
        println("LIVE nanogpt models=${models.size}, inclus=${models.count { it.inSubscription }}, avec prix=${models.count { it.price != null }}")
        // Requête authentifiée: une clé « abonnement seul » ne reçoit que les modèles inclus (~280 sur ~600).
        assertTrue(models.size >= 200)
        assertTrue(models.any { it.id == "nanogpt:z-ai/glm-5.3-flash" })
    }

    @Test
    fun accountIsReadable() = runBlocking {
        val account = api.account(key)
        assertTrue(account.balanceUsd != null)
        assertTrue(account.subscription != null)
    }

    @Test
    fun streamChatYieldsContentAndUsage() = runBlocking {
        val request = ChatRequest(
            "nanogpt:z-ai/glm-5.3-flash", listOf(ApiMessage("user", "Réponds uniquement: ok")), GenParams(maxTokens = 200),
            reasoningEffort = "low",
        )
        val events = withTimeout(120_000) { api.streamChat(key, request).toList() }
        println("LIVE events=${events.size}")
        assertTrue(events.any { it is StreamEvent.ContentDelta || it is StreamEvent.ReasoningDelta })
        assertTrue(events.any { it is StreamEvent.Usage })
        assertTrue(events.last() is StreamEvent.Finish)
    }

    @Test
    fun unknownModelIsReported() = runBlocking {
        try {
            api.streamChat(key, ChatRequest("nanogpt:x/inexistant", listOf(ApiMessage("user", "x")), GenParams())).toList()
            fail("exception attendue")
        } catch (e: FireworksException) {
            assertEquals(FireworksException.ModelNotFound::class, e::class)
        }
    }
}
