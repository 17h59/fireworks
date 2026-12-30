package app.fwchat.data.net

import app.fwchat.data.DataJson
import app.fwchat.domain.WebException
import app.fwchat.domain.WebResult
import app.fwchat.domain.WebSource
import app.fwchat.domain.WebTools
import app.fwchat.domain.siteName
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Recherche et lecture par le serveur MCP public d'Exa (sans clé, débit limité). Les appels passent un par un; un 429
 * est retenté une seule fois.
 */
class ExaWebTools(
    client: OkHttpClient,
    private val url: String = "https://mcp.exa.ai/mcp",
    private val retryDelayMs: Long = 3_000,
) : WebTools {
    private val http = client.newBuilder().readTimeout(40, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build()
    private val turn = Mutex()

    override suspend fun search(query: String): List<WebResult> {
        val text = call("web_search_exa") {
            put("query", query)
            // Obligatoire pour ce service; rien de la conversation n'y est ajouté.
            put("objective", query)
            put("numResults", RESULTS)
        }
        return parseResults(text)
    }

    override suspend fun read(url: String, maxChars: Int): String = call("web_fetch_exa") {
        putJsonArray("urls") { add(url) }
        put("maxCharacters", maxChars)
    }.ifBlank { throw WebException("Page vide ou illisible.") }

    private suspend fun call(tool: String, arguments: JsonObjectBuilder.() -> Unit): String {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            putJsonObject("params") {
                put("name", tool)
                putJsonObject("arguments", arguments)
            }
        }.toString()
        return turn.withLock {
            var (code, text) = post(body)
            if (code == 429) {
                delay(retryDelayMs)
                post(body).let { (c, t) -> code = c; text = t }
            }
            when {
                code == 429 -> throw WebException("Recherche web saturée pour l'instant (limite du service gratuit).")
                code !in 200..299 -> throw WebException("Recherche web indisponible (erreur $code).")
                else -> parseAnswer(text)
            }
        }
    }

    private suspend fun post(body: String): Pair<Int, String> {
        val request = Request.Builder().url(url)
            .header("Accept", "application/json, text/event-stream")
            .post(body.toRequestBody(JSON))
            .build()
        return try {
            suspendCancellableCoroutine { cont ->
                val call = http.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    // Le corps est lu ici, sur le thread d'OkHttp.
                    override fun onResponse(call: Call, response: Response) {
                        val result = runCatching { response.use { it.code to it.body.string() } }
                        if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
                    }
                })
            }
        } catch (e: IOException) {
            throw WebException("Recherche web injoignable : vérifie ta connexion.", e)
        }
    }

    internal companion object {
        const val RESULTS = 6
        private val JSON = "application/json".toMediaType()

        /** Réponse JSON-RPC, seule ou dans un flux SSE. */
        fun parseAnswer(body: String): String {
            val candidates = if (body.trimStart().startsWith("{")) listOf(body) else {
                body.split(Regex("\\r?\\n\\r?\\n")).map { event ->
                    event.lines().filter { it.startsWith("data:") }.joinToString("\n") { it.removePrefix("data:").removePrefix(" ") }
                }
            }
            for (json in candidates) {
                val root = runCatching { DataJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: continue
                root.obj("error")?.let { throw WebException("Recherche web refusée : ${it.str("message").orEmpty().take(200)}") }
                val result = root.obj("result") ?: continue
                val text = (result["content"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("\n")
                if (result.bool("isError") == true) throw WebException("Page ou recherche en échec : ${text.take(200)}")
                return text
            }
            throw WebException("Réponse illisible du service de recherche.")
        }

        private val HEADER = Regex("(?m)^Title: (.*)\\r?\\nURL: (https?://\\S+).*$")

        fun parseResults(text: String): List<WebResult> {
            val heads = HEADER.findAll(text).toList()
            return heads.mapIndexed { i, m ->
                val end = heads.getOrNull(i + 1)?.range?.first ?: text.length
                val body = text.substring(m.range.last + 1, end).trim().removeSuffix("---").trim()
                    .replace(Regex("(?m)^(Published|Author): N/A\\r?\\n?"), "")
                WebResult(WebSource(m.groupValues[1].trim().takeIf { it.isNotEmpty() && it != "N/A" } ?: siteName(m.groupValues[2]), m.groupValues[2]), body)
            }.distinctBy { it.source.url }
        }
    }
}
