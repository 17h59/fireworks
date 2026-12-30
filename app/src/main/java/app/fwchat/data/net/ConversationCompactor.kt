package app.fwchat.data.net

import app.fwchat.domain.ApiImage
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.Compaction
import app.fwchat.domain.CompactionException
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.CompactionPlanner
import app.fwchat.domain.CompactionProgress
import app.fwchat.domain.CompactionPrompts
import app.fwchat.domain.CompactionText
import app.fwchat.domain.ContextEstimator
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.Message
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ReasoningEffort
import app.fwchat.domain.Role
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.TOKENS_PER_IMAGE
import app.fwchat.domain.imageLimits
import kotlinx.coroutines.flow.Flow

/**
 * Fait résumer des messages par le modèle du chat, en plusieurs étapes si tout ne tient pas dans son contexte. N'écrit
 * rien en base. Tout échec est une [CompactionException] (ou l'erreur d'API, à traduire par l'appelant).
 */
internal class ConversationCompactor(
    private val modelId: String,
    private val info: ModelInfo?,
    systemPrompt: String?,
    /** Limite du modèle en tokens, 0 = inconnue. */
    private val context: Int,
    private val charsPerToken: Double,
    private val planner: ImagePlanner?,
    private val call: suspend (ChatRequest) -> Flow<StreamEvent>,
) {
    /** Message, ou morceau d'un message trop long pour une seule étape. */
    private class Piece(val role: Role, val text: String, val images: List<String>)

    private val provider = Provider.fromModelId(modelId)
    /** Pour référence seulement: un très long prompt n'a pas à prendre la place de la conversation. */
    private val systemPrompt = systemPrompt?.take(((if (context > 0) context else UNKNOWN_CONTEXT) / 5 * charsPerToken).toInt())
    private val vision = info?.supportsImageInput != false && planner != null

    /** [before] = derniers messages déjà couverts par [previous], pour situer les premiers de [messages]. */
    suspend fun summarize(
        messages: List<Message>, previous: Compaction?, before: List<Message>, kind: CompactionKind?, onProgress: (CompactionProgress) -> Unit,
    ): Pair<CompactionKind, String> {
        val limit = if (context > 0) context else UNKNOWN_CONTEXT
        val source = messages.sumOf { ContextEstimator.cost(it, charsPerToken, vision) }
        val target = CompactionPlanner.summaryTokens(context, source, tokens(previous?.summary.orEmpty()))
        val output = minOf(target * 2 + REASONING_RESERVE, limit / 3)

        var remaining = messages.map { Piece(it.role, it.content, it.images) }
        var summary = previous?.summary
        var recent = excerpt(before.map { Piece(it.role, it.content, emptyList()) })
        var chosen = kind
        var shrink = 1.0
        var done = 0
        while (remaining.isNotEmpty()) {
            val room = ((limit - output - tokens(CompactionPrompts.system(chosen, 1000)) - tokens(systemPrompt.orEmpty()) -
                tokens(summary.orEmpty()) - tokens(recent) - MARGIN) * SAFETY * shrink).toInt()
            if (room < MIN_ROOM) throw CompactionException("Le contexte de ce modèle est trop petit pour résumer la conversation.")
            val pieces = remaining.flatMap { fit(it, room) }
            val steps = group(pieces, room)
            onProgress(CompactionProgress(done, done + steps.size))
            val answer = try {
                ask(steps.first(), summary, recent, chosen, target, output)
            } catch (e: FireworksException.ContextLengthExceeded) {
                // Estimation trop optimiste: on retente avec des morceaux plus petits.
                if (shrink < 0.3) throw e
                shrink /= 2
                continue
            }
            chosen = answer.first
            summary = answer.second
            done++
            recent = excerpt(steps.first())
            remaining = pieces.drop(steps.first().size)
        }
        return chosen!! to summary!!
    }

    /** Fin des deux derniers messages. */
    private fun excerpt(pieces: List<Piece>): String = pieces.filter { it.text.isNotBlank() }.takeLast(2)
        .joinToString("") { p -> CompactionPrompts.message(p.role, p.text.trim().let { if (it.length > EXCERPT_CHARS) "…" + it.takeLast(EXCERPT_CHARS) else it }) }

    private fun cost(p: Piece) = tokens(p.text) + (if (vision) p.images.size * TOKENS_PER_IMAGE else 0) + 2 * ContextEstimator.MESSAGE_OVERHEAD

    /** Découpe un message qui ne tient pas dans [room] tokens: ses images par lots, puis son texte, de préférence en fin de ligne. */
    private fun fit(p: Piece, room: Int): List<Piece> {
        if (cost(p) <= room) return listOf(p)
        val out = ArrayList<Piece>()
        p.images.chunked(if (vision) maxOf(1, room / TOKENS_PER_IMAGE - 1) else p.images.size.coerceAtLeast(1)).mapTo(out) { Piece(p.role, "", it) }
        val size = (room * 0.95 * charsPerToken).toInt() - 1
        var at = 0
        while (at < p.text.length) {
            var end = minOf(p.text.length, at + size)
            if (end < p.text.length) p.text.lastIndexOf('\n', end - 1).let { if (it > at + size / 2) end = it + 1 }
            out += Piece(p.role, p.text.substring(at, end), emptyList())
            at = end
        }
        return out
    }

    private fun group(pieces: List<Piece>, room: Int): List<List<Piece>> {
        val steps = ArrayList<ArrayList<Piece>>()
        var used = 0
        for (p in pieces) {
            val cost = cost(p)
            if (steps.isEmpty() || used + cost > room) {
                steps += ArrayList<Piece>()
                used = 0
            }
            steps.last() += p
            used += cost
        }
        return steps
    }

    private fun tokens(text: String) = ContextEstimator.tokens(text.length, charsPerToken)

    private suspend fun ask(
        pieces: List<Piece>, previous: String?, before: String, kind: CompactionKind?, target: Int, output: Int,
    ): Pair<CompactionKind, String> {
        var words = (target * WORDS_PER_TOKEN).toInt()
        val (transcript, images) = transcript(pieces)
        val user = ApiMessage("user", CompactionPrompts.user(systemPrompt, previous, before, transcript, kind), images)
        var effort = true
        repeat(MAX_TRIES) { attempt ->
            val request = request(listOf(ApiMessage("system", CompactionPrompts.system(kind, words)), user), output, effort)
            val text = StringBuilder()
            var finish: String? = null
            try {
                call(request).collect {
                    when (it) {
                        is StreamEvent.ContentDelta -> text.append(it.text)
                        is StreamEvent.Finish -> finish = it.reason
                        else -> Unit
                    }
                }
            } catch (e: FireworksException.Http) {
                // Réglage de réflexion refusé par ce modèle: une relance sans lui.
                if (e.code !in setOf(400, 422) || !effort) throw e
                effort = false
                return@repeat
            }
            if (finish == "length") {
                words = words / 2
                if (attempt < MAX_TRIES - 1) return@repeat
                throw CompactionException("Le résumé a été coupé avant la fin. Réessaie ou choisis un autre modèle.")
            }
            if (text.isBlank()) throw CompactionException("Le modèle a renvoyé un résumé vide.")
            return CompactionText.parse(text.toString(), kind)
                ?: throw CompactionException("Le modèle n'a pas écrit de résumé exploitable. Réessaie ou choisis un autre modèle.")
        }
        throw CompactionException("Le modèle n'a pas pu écrire le résumé. Réessaie ou choisis un autre modèle.")
    }

    private suspend fun transcript(pieces: List<Piece>): Pair<String, List<ApiImage>> {
        val names = pieces.flatMap { it.images }
        val files = if (vision && names.isNotEmpty()) planner!!.plan(names, provider.imageLimits).files else emptyList()
        val images = ArrayList<ApiImage>()
        var next = 0
        val text = buildString {
            for (p in pieces) {
                val notes = p.images.map {
                    val file = files.getOrNull(next++)
                    if (file == null) "[image non lisible]" else {
                        images += ApiImage(file)
                        "[image n°${images.size}, jointe]"
                    }
                }
                val body = (listOf(p.text) + notes).filter { it.isNotBlank() }.joinToString("\n")
                if (body.isNotEmpty()) append(CompactionPrompts.message(p.role, body))
            }
        }
        return text to images
    }

    private fun request(messages: List<ApiMessage>, maxTokens: Int, effort: Boolean): ChatRequest =
        auxiliaryRequest(modelId, info, messages, GenParams(temperature = TEMPERATURE, maxTokens = maxTokens), lowEffort = effort)

    private companion object {
        const val UNKNOWN_CONTEXT = 32_768
        /** Certains modèles réfléchissent quoi qu'on demande, et cette réflexion compte dans max_tokens. */
        const val REASONING_RESERVE = 4_000
        const val MARGIN = 200
        const val EXCERPT_CHARS = 700
        const val SAFETY = 0.9
        const val MIN_ROOM = 300
        const val TEMPERATURE = 0.4
        const val WORDS_PER_TOKEN = 0.6
        const val MAX_TRIES = 3
    }
}

/** Requête de service (résumé, choix d'une recherche): le moins de réflexion que le modèle accepte. */
internal fun auxiliaryRequest(
    modelId: String, info: ModelInfo?, messages: List<ApiMessage>, params: GenParams, lowEffort: Boolean = true,
): ChatRequest {
    if (!lowEffort) return ChatRequest(modelId, messages, params)
    return when (Provider.fromModelId(modelId)) {
        Provider.NANOGPT -> {
            val supported = info?.reasoningEfforts
            val value = if (supported.isNullOrEmpty()) null else {
                ReasoningEffortMapping.resolve(ReasoningEffort.NONE, supported) ?: ReasoningEffortMapping.resolve(ReasoningEffort.LOW, supported)
            }
            ChatRequest(modelId, messages, params, reasoningEffort = value)
        }
        Provider.FIREWORKS -> ChatRequest(
            modelId, messages,
            params.copy(reasoningEffort = if (GenParamsCompat.supportsNoReasoning(modelId)) ReasoningEffort.NONE else ReasoningEffort.LOW),
        )
        Provider.FEATHERLESS -> ChatRequest(modelId, messages, params.copy(reasoningEffort = ReasoningEffort.NONE))
    }
}
