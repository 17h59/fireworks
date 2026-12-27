package app.fwchat.data.net

import app.fwchat.data.DataJson
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ReasoningEffort
import app.fwchat.domain.StreamEvent
import app.fwchat.ui.chat.ErrorKind
import app.fwchat.ui.chat.ErrorKinds
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Formats de NanoGPT (doc et catalogue public reel), servis par MockWebServer. */
class NanoGptApiImplTest {
    private lateinit var server: MockWebServer
    private lateinit var api: NanoGptApiImpl

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        api = api()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(attempts: Int = 1) = NanoGptApiImpl(
        OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
        server.url("/api").toString(), maxAttempts = attempts, retryBaseDelayMs = 1,
    )

    private val request =
        ChatRequest("nanogpt:z-ai/glm-5.3-flash", listOf(ApiMessage("user", "salut")), GenParams(maxTokens = 50))

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun sse(vararg data: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(data.joinToString("") { "data: $it\n\n" })

    private fun err(code: String, msg: String = "m", extra: String = "") =
        """{"error":{"message":"$msg","type":"t","code":"$code"}$extra}"""

    private suspend fun failureOf(api: NanoGptApiImpl = this.api): FireworksException = try {
        api.streamChat("KEY", request).toList(); throw AssertionError("exception attendue")
    } catch (e: FireworksException) {
        e
    }

    private val ok = arrayOf(
        """{"choices":[{"index":0,"delta":{"role":"assistant","reasoning":"Je pense"},"finish_reason":null}]}""",
        """{"choices":[{"index":0,"delta":{"content":"ok"},"finish_reason":null}]}""",
        """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":8,"completion_tokens":20,"completion_tokens_details":{"reasoning_tokens":15}}}""",
        "[DONE]",
    )

    @Test
    fun streamSeparatesReasoningContentAndUsageInTheFinalFrame() = runBlocking {
        server.enqueue(sse(*ok))
        val events = api.streamChat("KEY", request).toList()
        assertEquals(
            listOf(
                StreamEvent.ReasoningDelta("Je pense"), StreamEvent.ContentDelta("ok"),
                StreamEvent.Usage(8, 20, 15), StreamEvent.Finish("stop"),
            ),
            events,
        )
        val sent = server.takeRequest()
        assertEquals("/api/v1/chat/completions", sent.path)
        assertEquals("Bearer KEY", sent.getHeader("Authorization"))
        val body = DataJson.parseToJsonElement(sent.body.readUtf8()) as JsonObject
        assertEquals("z-ai/glm-5.3-flash", body["model"]!!.jsonPrimitive.content)
        assertEquals("true", body["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.content)
        assertNull(body["reasoning_effort"])
    }

    @Test
    fun onlyTheAdaptedEffortIsSent() {
        val raw = request.copy(params = GenParams(reasoningEffort = ReasoningEffort.NONE))
        assertFalse("reasoning" in NanoGptApiImpl.buildChatBody(raw))
        assertTrue("\"reasoning_effort\":\"xhigh\"" in NanoGptApiImpl.buildChatBody(raw.copy(reasoningEffort = "xhigh")))
    }

    @Test
    fun midStreamErrorFrameFailsEvenWithAChoice() = runBlocking {
        server.enqueue(
            sse(
                ok[1],
                """{"choices":[{"index":0,"delta":{},"finish_reason":"error"}],"error":{"status":503,"message":"x","code":"service_unavailable"}}""",
                "[DONE]",
            ),
        )
        assertTrue(failureOf(api(attempts = 3)) is FireworksException.NoCapacity)
        assertEquals("jamais de relance apres un premier delta", 1, server.requestCount)
    }

    @Test
    fun errorsAreMapped() {
        fun map(status: Int, body: String) = mapNanoGptError(status, body)
        assertTrue(map(401, err("invalid_api_key")) is FireworksException.Unauthorized)
        assertTrue(map(401, err("malformed_api_key")) is FireworksException.Unauthorized)
        assertTrue(map(400, err("model_not_supported")) is FireworksException.ModelNotFound)
        assertTrue(map(404, err("model_not_found")) is FireworksException.ModelNotFound)
        assertTrue(map(400, err("context_length_exceeded")) is FireworksException.ContextLengthExceeded)
        assertTrue(map(503, err("all_fallbacks_failed")) is FireworksException.NoCapacity)
        assertTrue(map(400, err("reasoning_required")) is FireworksException.Http)
        val credit = map(402, """{"error":"Insufficient balance","requiredBalance":0.0035,"status":402}""")
        assertEquals("Crédit NanoGPT insuffisant. Recharge ton compte puis réessaie.", credit.toUserMessage())
        assertTrue(map(0, """{"error":"Insufficient balance","status":402}""") is FireworksException.InsufficientCredit)
    }

    @Test
    fun forbiddenIsNotAnInvalidKeyAndHtmlIsNeverShown() {
        val e = mapNanoGptError(403, err("model_not_allowed", "Model not allowed for this key"))
        assertEquals("Accès refusé par NanoGPT: Model not allowed for this key", e.toUserMessage())
        assertEquals(ErrorKind.MODEL_NOT_IN_PLAN, ErrorKinds.classify(e.toUserMessage()))
        assertEquals("Accès refusé par NanoGPT.", mapNanoGptError(403, "<!DOCTYPE html><html>").toUserMessage())
        assertEquals("Erreur du serveur (HTTP 502).", mapNanoGptError(502, "<html>").toUserMessage())
    }

    @Test
    fun subscriptionOnlyKeyOnPaidModelIsNotRetriedAndOffersAnotherModel() = runBlocking {
        server.enqueue(json(err("api_key_subscription_only", extra = ""","failure":{"retryable":false}"""), 429))
        val e = failureOf(api(attempts = 3))
        assertEquals(1, server.requestCount)
        assertEquals("Ce modèle est hors de ton abonnement NanoGPT. Choisis un modèle marqué « Inclus ».", e.toUserMessage())
        assertEquals(ErrorKind.MODEL_NOT_IN_PLAN, ErrorKinds.classify(e.toUserMessage()))
    }

    @Test
    fun nonRetryable429AndThrottledKeyAreNotRetried() = runBlocking {
        server.enqueue(json(err("quota", "Weekly quota used", ""","failure":{"retryable":false}"""), 429))
        assertEquals("Limite d'utilisation de ta clé atteinte: Weekly quota used", failureOf(api(3)).toUserMessage())
        server.enqueue(json(err("authentication_rate_limited"), 429).setHeader("Retry-After", "1"))
        val throttled = failureOf(api(3))
        assertTrue(throttled is FireworksException.KeyThrottled)
        assertEquals(ErrorKind.INVALID_KEY, ErrorKinds.classify(throttled.toUserMessage()))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun ordinary429And503AreRetriedAndLongRetryAfterIsNot() = runBlocking {
        server.enqueue(json(err("rate_limit_exceeded"), 429).setHeader("Retry-After", "0"))
        server.enqueue(json(err("service_unavailable"), 503).setHeader("Retry-After", "0"))
        server.enqueue(sse(*ok))
        assertEquals(StreamEvent.Finish("stop"), api(3).streamChat("KEY", request).toList().last())
        assertEquals(3, server.requestCount)
        server.enqueue(json(err("claude_route_temporarily_unavailable"), 503).setHeader("Retry-After", "600"))
        assertTrue(failureOf(api(3)) is FireworksException.NoCapacity)
        server.enqueue(json(err("api_key_rpd_limit"), 429).setHeader("Retry-After", "36000"))
        assertEquals("Trop de requêtes (limite atteinte). Réessaie dans 10 h.", failureOf(api(3)).toUserMessage())
        assertEquals(5, server.requestCount)
    }

    // ---------------------------------------------------------------- modeles

    private fun fixture() = javaClass.getResource("/nanogpt_models.json")!!.readText()

    @Test
    fun modelsAreParsedFromTheRealCatalogueFormat() = runBlocking {
        server.enqueue(json(fixture()))
        val models = api.listModels("KEY").associateBy { it.id }
        val sent = server.takeRequest()
        assertEquals("/api/v1/models?detailed=true", sent.path)
        assertNull("la liste est publique: la cle n'est pas envoyee", sent.getHeader("Authorization"))

        assertFalse("modele en pause", "nanogpt:TEE/kimi-k3" in models)
        assertEquals(7, models.size)
        val glm = models.getValue("nanogpt:z-ai/glm-5.3-flash")
        assertEquals(Provider.NANOGPT, glm.provider)
        assertEquals("GLM 5.3 Flash", glm.displayName)
        assertEquals("glm-5.3-flash", glm.shortId)
        assertEquals(1048576, glm.contextLength)
        assertTrue(glm.supportsImageInput && glm.supportsTools && glm.inSubscription)
        assertEquals(listOf("low", "high", "max"), glm.reasoningEfforts)
        assertEquals(0.1, glm.price!!.inputPerM, 1e-9)
        assertEquals(0.3, glm.price!!.outputPerM, 1e-9)
        assertEquals(0.025, glm.price!!.cachedInputPerM, 1e-9)
        assertNull("l'inclusion depend du compte, pas de la liste", glm.availableOnPlan)
        assertFalse(models.getValue("nanogpt:qwen/qwen3.8-max-prime").inSubscription)
        assertNull(models.getValue("nanogpt:fastgpt").price)
        assertEquals("minimax-m3:thinking", models.getValue("nanogpt:minimax/minimax-m3:thinking").shortId)
        assertEquals("gemma-4-26b-a4b-it-musica", models.getValue("nanogpt:gemma-4-26b-a4b-it-musica").shortId)
    }

    @Test
    fun malformedFieldsDoNotLoseTheList() = runBlocking {
        server.enqueue(
            json(
                """{"data":[{"id":"a/b","context_length":"x","pricing":[],"capabilities":null,"subscription":"?","reasoning_efforts":{}},
                {"name":"sans id"},{"id":"img/x","architecture":{"output_modalities":["image"]}}]}""",
            ),
        )
        val m = api.listModels("K").single()
        assertEquals("nanogpt:a/b", m.id)
        assertEquals("b", m.displayName)
        assertNull(m.reasoningEfforts)
        assertNull(m.price)
    }

    // ---------------------------------------------------------------- compte

    private val usage = """{"active":true,"state":"active","allowOverage":false,
        "limits":{"dailyInputTokens":null,"weeklyInputTokens":60000000,"dailyImages":null},
        "dailyInputTokens":null,"weeklyInputTokens":{"used":26700000,"remaining":33300000,"percentUsed":0.445,"resetAt":1798934400000},
        "routing":{"recommendedMode":"subscription","billingMode":"subscription_only","paidSpendPolicyAllowsBalance":false}}"""

    @Test
    fun accountReadsBalanceAndSubscription() = runBlocking {
        server.enqueue(json("""{"usd_balance":"0.00000000","nano_balance":"0"}"""))
        server.enqueue(json(usage))
        val a = api.account("KEY")
        assertEquals(0.0, a.balanceUsd!!, 0.0)
        val sub = a.subscription!!
        assertTrue(sub.active)
        assertEquals(false, sub.paidUsageAllowed)
        assertNull(sub.daily)
        assertEquals(26_700_000L, sub.weekly!!.used)
        assertEquals(60_000_000L, sub.weekly!!.limit)
        assertEquals(0.445f, sub.weekly!!.fraction!!, 1e-6f)
        val balance = server.takeRequest()
        assertEquals("POST /api/check-balance", balance.method + " " + balance.path)
        assertEquals("Bearer KEY", balance.getHeader("Authorization"))
        assertEquals("GET /api/subscription/v1/usage", server.takeRequest().let { it.method + " " + it.path })
    }

    @Test
    fun degradedCountersAreUnknownNotFull() = runBlocking {
        server.enqueue(json("""{"usd_balance":"1.5"}"""))
        server.enqueue(
            json(
                """{"active":true,"limits":{"weeklyInputTokens":100},"weeklyInputTokens":{"used":null,"remaining":null,"percentUsed":null,"resetAt":null,"degraded":true}}""",
            ),
        )
        val q = api.account("KEY").subscription!!.weekly!!
        assertNull(q.used)
        assertNull(q.fraction)
        assertEquals(100L, q.limit)
    }

    @Test
    fun refusedKeyThrowsButOneBrokenEndpointDoesNot() = runBlocking {
        server.enqueue(json(err("invalid_api_key"), 401))
        try {
            api.account("KEY"); fail("exception attendue")
        } catch (e: FireworksException.Unauthorized) {
            // attendu
        }
        server.enqueue(json("{}", 500))
        server.enqueue(json(usage))
        val a = api.account("KEY")
        assertNull(a.balanceUsd)
        assertTrue(a.subscription!!.active)
        server.enqueue(json("{}", 500)); server.enqueue(json("{}", 500))
        try {
            api.account("KEY"); fail("exception attendue")
        } catch (e: FireworksException.Http) {
            assertEquals(500, e.code)
        }
    }

    @Test
    fun effortMapsToTheNearestSupportedLevel() {
        val r = ReasoningEffortMapping::resolve
        assertNull(r(null, listOf("low")))
        assertEquals("none", r(ReasoningEffort.NONE, listOf("none", "high")))
        assertNull("none jamais envoye s'il n'est pas annonce", r(ReasoningEffort.NONE, listOf("low", "high", "max")))
        assertNull(r(ReasoningEffort.NONE, null))
        assertEquals("high", r(ReasoningEffort.LOW, listOf("none", "high")))
        assertEquals("high", r(ReasoningEffort.MEDIUM, listOf("low", "high", "max")))
        assertEquals("xhigh", r(ReasoningEffort.MAX, listOf("low", "medium", "high", "xhigh")))
        assertEquals("high", r(ReasoningEffort.HIGH, null))
        assertNull(r(ReasoningEffort.HIGH, emptyList()))
        assertNull(r(ReasoningEffort.HIGH, listOf("none")))
    }

    @Test
    fun cacheKeepsNanoGptFieldsAndStaysCompactForFeatherless() = runBlocking {
        val f = java.io.File.createTempFile("nano", ".json")
        server.enqueue(json(fixture()))
        val models = applySubscription(
            api.listModels("K"), app.fwchat.domain.SubscriptionInfo(true, null, null, false),
        )
        CompactModelCache(f).write(models)
        assertEquals(models, CompactModelCache(f).read())
        CompactModelCache(f).write(listOf(ModelInfo("a/b", "b", 8192, false, false)))
        assertEquals("""{"m":[{"i":"a/b","c":8192}]}""", f.readText())
        f.delete()
        Unit
    }
}
