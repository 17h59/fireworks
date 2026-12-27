package app.fwchat.data.net

import app.fwchat.data.DataJson
import app.fwchat.domain.AccountInfo
import app.fwchat.domain.ChatApi
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.FireworksException
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelPrice
import app.fwchat.domain.NANOGPT_ID_PREFIX
import app.fwchat.domain.Provider
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.SubscriptionInfo
import app.fwchat.domain.TokenQuota
import app.fwchat.domain.apiModelId
import app.fwchat.domain.shortModelName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.random.Random

/**
 * Client NanoGPT (compatible OpenAI). Aucune dépendance Android.
 *
 * - Hôte: `api.nano-gpt.com` (hôte API direct de la doc). `nano-gpt.com`, le site, peut répondre par une page
 *   anti-robot (403 HTML) qu'une app ne peut pas résoudre.
 * - Ids: préfixés en interne par [NANOGPT_ID_PREFIX], retiré dans la requête.
 * - Liste: `GET /v1/models?detailed=true`, publique: la clé est validée par [account].
 * - Raisonnement: seul [ChatRequest.reasoningEffort] (déjà adapté au modèle) est envoyé.
 * - Paramètres d'échantillonnage inconnus d'un modèle: ignorés par le serveur, donc toujours envoyés.
 */
internal class NanoGptApiImpl(
    client: OkHttpClient,
    baseUrl: String = DEFAULT_BASE_URL,
    streamIdleTimeoutSeconds: Long = 180,
    maxAttempts: Int = 3,
    retryBaseDelayMs: Long = 1000,
    maxRetryAfterMs: Long = 20_000,
    random: Random = Random.Default,
) : OpenAiCompatClient(client, baseUrl, streamIdleTimeoutSeconds, maxAttempts, retryBaseDelayMs, maxRetryAfterMs, random),
    ChatApi {

    override val provider: Provider = Provider.NANOGPT
    override val chatUrl: String get() = "$base/v1/chat/completions"

    override fun chatBody(request: ChatRequest): String = buildChatBody(request)
    override fun mapHttpError(httpCode: Int, body: String, retryAfter: String?): FireworksException =
        mapNanoGptError(httpCode, body, retryAfter)

    override fun isRetryable(e: FireworksException): Boolean = when (e) {
        is FireworksException.RateLimited -> e.retryable
        is FireworksException.NoCapacity -> true
        is FireworksException.Http -> e.code == 408 || e.code in 500..599
        else -> false
    }

    override fun streamChat(apiKey: String, request: ChatRequest): Flow<StreamEvent> = stream(apiKey, request)

    // ---------------------------------------------------------------- compte

    /** Solde puis abonnement. Une clé refusée lève; une seule des deux lectures en échec laisse l'autre utilisable. */
    override suspend fun account(apiKey: String): AccountInfo {
        val balance = lenient { readBalance(apiKey) }
        val subscription = lenient { readSubscription(apiKey) }
        if (balance.isFailure && subscription.isFailure) throw balance.exceptionOrNull()!!
        return AccountInfo(balance.getOrNull(), subscription.getOrNull())
    }

    /** Capture les pannes, mais laisse passer une clé refusée ou bloquée. */
    private inline fun <T> lenient(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: FireworksException.Unauthorized) {
        throw e
    } catch (e: FireworksException.KeyThrottled) {
        throw e
    } catch (e: FireworksException) {
        Result.failure(e)
    }

    private suspend fun readBalance(apiKey: String): Double? {
        val request = Request.Builder().url("$base/check-balance")
            .header("Authorization", "Bearer $apiKey").header("Accept", "application/json")
            .post("{}".toRequestBody(JSON_MEDIA)).build()
        val response = execute(request)
        val text = withContext(Dispatchers.IO) {
            try {
                response.use { it.body.string() }
            } catch (e: IOException) {
                throw FireworksException.Network(e)
            }
        }
        return parseObject(text)["usd_balance"].asDouble()
    }

    private suspend fun readSubscription(apiKey: String): SubscriptionInfo {
        val o = parseObject(getText("$base/subscription/v1/usage", apiKey))
        val limits = o.obj("limits")
        fun quota(key: String): TokenQuota? {
            val q = o.obj(key)
            val limit = limits?.get(key).asLong()
            if (q == null && limit == null) return null
            // `degraded`: compteurs indisponibles, à montrer comme inconnus et non comme un quota plein.
            val reliable = q?.bool("degraded") != true
            return TokenQuota(
                used = q?.get("used").asLong().takeIf { reliable },
                limit = limit,
                remaining = q?.get("remaining").asLong().takeIf { reliable },
                resetAtMs = q?.get("resetAt").asLong()?.takeIf { it > 0 },
            )
        }
        return SubscriptionInfo(
            active = o.bool("active") == true,
            weekly = quota("weeklyInputTokens"),
            daily = quota("dailyInputTokens"),
            paidUsageAllowed = o.obj("routing")?.bool("paidSpendPolicyAllowsBalance"),
        )
    }

    private fun parseObject(text: String): JsonObject = try {
        DataJson.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: throw FireworksException.Network(IOException("Réponse illisible du serveur"))

    // ---------------------------------------------------------------- listModels

    /** Liste publique: aucune clé envoyée. */
    @OptIn(ExperimentalSerializationApi::class)
    override suspend fun listModels(apiKey: String): List<ModelInfo> {
        val response = getResponse("$base/v1/models?detailed=true", null)
        return withContext(Dispatchers.IO) {
            try {
                response.use { r ->
                    DataJson.decodeFromStream<ModelsPage>(r.body.byteStream()).data
                        .mapNotNull { it.toModelInfo() }.distinctBy { it.id }
                }
            } catch (e: IOException) {
                throw FireworksException.Network(e)
            } catch (e: IllegalArgumentException) { // dont SerializationException
                throw FireworksException.Network(IOException("Réponse illisible du serveur", e))
            }
        }
    }

    @Serializable
    private class ModelsPage(val data: List<ModelDto> = emptyList())

    /** Tolérant: tout est optionnel. */
    @Serializable
    private class ModelDto(
        val id: String? = null,
        val name: JsonElement? = null,
        val available: JsonElement? = null,
        @SerialName("context_length") val contextLength: JsonElement? = null,
        val architecture: JsonElement? = null,
        val capabilities: JsonElement? = null,
        @SerialName("reasoning_efforts") val reasoningEfforts: JsonElement? = null,
        val pricing: JsonElement? = null,
        val subscription: JsonElement? = null,
        val category: JsonElement? = null,
    ) {
        fun toModelInfo(): ModelInfo? {
            val realId = id?.takeIf { it.isNotBlank() } ?: return null
            if (available.asBool() == false) return null
            val outputs = ((architecture as? JsonObject)?.get("output_modalities") as? JsonArray)?.strings()
            if (outputs != null && "text" !in outputs) return null
            val caps = capabilities as? JsonObject
            val id = NANOGPT_ID_PREFIX + realId
            return ModelInfo(
                id = id,
                displayName = (name as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: shortModelName(id),
                contextLength = contextLength.asInt()?.coerceAtLeast(0) ?: 0,
                supportsImageInput = caps?.bool("vision") == true,
                supportsTools = caps?.bool("tool_calling") == true,
                price = price(),
                reasoningEfforts = (reasoningEfforts as? JsonArray)?.strings()
                    ?: emptyList<String>().takeIf { caps?.bool("reasoning") == false },
                inSubscription = (subscription as? JsonObject)?.bool("included") == true,
                taggedUncensored = (category as? JsonPrimitive)?.contentOrNull.equals("uncensored", ignoreCase = true),
            )
        }

        private fun price(): ModelPrice? {
            val p = pricing as? JsonObject ?: return null
            val input = p["prompt"].asDouble()?.takeIf { it >= 0 } ?: return null
            val output = p["completion"].asDouble()?.takeIf { it >= 0 } ?: return null
            val cached = p["cacheReadInputPer1kTokens"].asDouble()?.takeIf { it >= 0 }?.times(1000)
            return ModelPrice(input, output, cached ?: input)
        }

        private fun JsonArray.strings(): List<String> = mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.nano-gpt.com/api"

        internal fun buildChatBody(request: ChatRequest): String {
            val p = request.params
            return buildJsonObject {
                put("model", apiModelId(request.model))
                putJsonArray("messages") {
                    request.messages.forEach { m ->
                        addJsonObject {
                            put("role", m.role)
                            putContent(m)
                        }
                    }
                }
                put("stream", true)
                putJsonObject("stream_options") { put("include_usage", true) }
                p.temperature?.let { put("temperature", it) }
                p.topP?.let { put("top_p", it) }
                p.topK?.let { put("top_k", it) }
                p.minP?.let { put("min_p", it) }
                p.maxTokens?.let { put("max_tokens", it) }
                if (p.stop.isNotEmpty()) putJsonArray("stop") { p.stop.forEach { add(JsonPrimitive(it)) } }
                p.frequencyPenalty?.let { put("frequency_penalty", it) }
                p.presencePenalty?.let { put("presence_penalty", it) }
                p.repetitionPenalty?.let { put("repetition_penalty", it) }
                p.seed?.let { put("seed", it) }
                request.reasoningEffort?.let { put("reasoning_effort", it) }
            }.toString()
        }
    }
}

private fun JsonElement?.asDouble(): Double? = (this as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
private fun JsonElement?.asLong(): Long? = asDouble()?.toLong()

/**
 * Erreurs NanoGPT: `{"error":{"message","type","code","status"},"failure":{"retryable"}}`, ou l'ancien
 * `{"error":"…","status":402}`. Dans un flux ([httpCode] hors 4xx/5xx), le statut est lu dans le corps.
 */
internal fun mapNanoGptError(httpCode: Int, body: String, retryAfter: String? = null): FireworksException {
    val root = runCatching { DataJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val err = root?.obj("error")
    val message = err?.str("message") ?: root?.str("error") ?: root?.str("message").orEmpty()
    val code = (err?.str("code") ?: root?.str("code"))?.lowercase()
    val status = if (httpCode in 400..599) httpCode else err?.int("status") ?: root?.int("status") ?: httpCode
    val wait = retryAfter?.trim()?.toIntOrNull() ?: err?.int("retry_after")
    val text = message.ifBlank { "HTTP $status" }
    mapPayloadError(status, message, code)?.let { return it }
    return when {
        code == "authentication_rate_limited" -> FireworksException.KeyThrottled(text, wait)
        status == 401 || code == "invalid_api_key" -> FireworksException.Unauthorized(text)
        code == "api_key_subscription_only" -> FireworksException.ModelNotInPlan(text, Provider.NANOGPT)
        status == 402 || code?.endsWith("_balance_required") == true ->
            FireworksException.InsufficientCredit(text, Provider.NANOGPT)
        status == 404 || code == "model_not_found" || code == "model_not_supported" ->
            FireworksException.ModelNotFound(text)
        status == 429 || code == "rate_limit_exceeded" ->
            FireworksException.RateLimited(text, wait, retryable = root?.obj("failure")?.bool("retryable") != false)
        status == 503 || code == "model_not_available" -> FireworksException.NoCapacity(text, wait)
        status == 403 -> FireworksException.Forbidden(message, Provider.NANOGPT)
        isContextErrorText(message.lowercase(), code) -> FireworksException.ContextLengthExceeded(text)
        // Page HTML (passerelle, anti-robot): jamais montrée à l'utilisateur.
        else -> FireworksException.Http(status, if (root != null) body else "")
    }
}
