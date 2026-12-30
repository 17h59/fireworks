package app.fwchat.data.net

import app.fwchat.data.DataJson
import app.fwchat.domain.ApiImage
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.FireworksException
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.util.Base64

/** Contenu d'un message: simple chaîne sans image, sinon tableau de parties (texte puis images, dans l'ordre). */
internal fun JsonObjectBuilder.putContent(m: ApiMessage) {
    if (m.images.isEmpty()) {
        put("content", m.content)
        return
    }
    putJsonArray("content") {
        if (m.content.isNotBlank()) {
            addJsonObject {
                put("type", "text")
                put("text", m.content)
            }
        }
        m.images.forEach { image ->
            addJsonObject {
                put("type", "image_url")
                putJsonObject("image_url") { put("url", image.token) }
            }
        }
    }
}

/** Un message entier. Sans outils, le résultat est exactement `role` puis `content`. */
internal fun JsonObjectBuilder.putMessage(m: ApiMessage) {
    put("role", m.role)
    putContent(m)
    m.reasoning?.let { put("reasoning_content", it) }
    if (m.toolCalls.isNotEmpty()) putJsonArray("tool_calls") {
        m.toolCalls.forEach { call ->
            addJsonObject {
                put("id", call.id)
                put("type", "function")
                putJsonObject("function") {
                    put("name", call.name)
                    put("arguments", call.arguments)
                }
            }
        }
    }
    m.toolCallId?.let { put("tool_call_id", it) }
}

internal fun JsonObjectBuilder.putTools(request: ChatRequest) {
    if (request.tools.isNotEmpty()) putJsonArray("tools") {
        request.tools.forEach { tool ->
            addJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("parameters", DataJson.parseToJsonElement(tool.parameters))
                }
            }
        }
    }
}

internal val ChatRequest.hasImages: Boolean get() = messages.any { it.images.isNotEmpty() }

/** Corps de la requête: [json] où chaque jeton d'image est remplacé, à l'écriture, par le contenu du fichier. */
internal fun chatRequestBody(json: String, request: ChatRequest, media: MediaType): RequestBody =
    if (request.hasImages) ImageBody(json, request.messages.flatMap { it.images }, media) else json.toRequestBody(media)

/** Lit les fichiers par blocs jusqu'au réseau: 50 pages ne sont jamais ensemble en mémoire. Relisible (relances). */
private class ImageBody(json: String, private val images: List<ApiImage>, private val media: MediaType) : RequestBody() {
    private val pieces: List<ByteArray>

    init {
        // Les jetons apparaissent dans l'ordre des images.
        val out = ArrayList<ByteArray>(images.size + 1)
        var from = 0
        for (image in images) {
            val at = json.indexOf(image.token, from)
            check(at >= 0) { "Image absente du corps" }
            out += json.substring(from, at).toByteArray()
            from = at + image.token.length
        }
        out += json.substring(from).toByteArray()
        pieces = out
    }

    override fun contentType() = media

    override fun contentLength(): Long =
        pieces.sumOf { it.size.toLong() } + images.sumOf { PREFIX.length + ImageBudget.encodedSize(it.file.length()) }

    override fun writeTo(sink: BufferedSink) {
        val buffer = ByteArray(BLOCK)
        images.forEachIndexed { i, image ->
            sink.write(pieces[i])
            sink.writeUtf8(PREFIX)
            image.file.inputStream().use { input ->
                while (true) {
                    val n = input.readNBytes(buffer, 0, BLOCK)
                    if (n > 0) sink.write(Base64.getEncoder().encode(if (n == BLOCK) buffer else buffer.copyOf(n)))
                    if (n < BLOCK) break
                }
            }
        }
        sink.write(pieces.last())
    }

    private companion object {
        const val PREFIX = "data:image/jpeg;base64,"
        /** Multiple de 3: les blocs base64 se suivent sans remplissage. */
        const val BLOCK = 3 * 8 * 1024
    }
}

/** Erreurs liées aux images ou à la taille, communes à tous les fournisseurs; null si ce n'en est pas une. */
internal fun mapPayloadError(httpCode: Int, message: String, lowerCode: String?): FireworksException? {
    val lower = message.lowercase()
    return when {
        httpCode == 413 || lowerCode == "payload_too_large" -> FireworksException.RequestTooLarge(message)
        lowerCode == "image_input_not_supported" || lowerCode == "unsupported_input_modality" ->
            FireworksException.ImageNotSupported(message)
        (httpCode == 0 || httpCode == 400 || httpCode == 422) && "image" in lower &&
            ("not support" in lower || "unsupported" in lower) -> FireworksException.ImageNotSupported(message)
        else -> null
    }
}
