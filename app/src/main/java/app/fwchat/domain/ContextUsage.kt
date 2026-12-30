package app.fwchat.domain

import kotlin.math.ceil

/** Place prise dans le contexte du modèle par une conversation. */
data class ContextUsage(
    /** Mesure réelle: tokens lus + écrits par la dernière réponse du fil. null = pas de mesure valable. */
    val measured: Int?,
    /** Estimation de la prochaine requête, sans le message en cours de rédaction (la réflexion n'est pas renvoyée). */
    val next: Int,
    val charsPerToken: Double,
)

/**
 * Estime les tokens d'une requête sans tokenizer. Le rapport caractères / tokens dépend du modèle et de la langue: il
 * est recalé sur la dernière mesure réelle du fil.
 */
object ContextEstimator {
    /** Français courant; légèrement prudent. */
    const val DEFAULT_CHARS_PER_TOKEN = 3.3
    /** Balises de rôle ajoutées par le modèle de conversation. */
    const val MESSAGE_OVERHEAD = 5
    private const val MIN_CALIBRATION_TOKENS = 100

    fun tokens(chars: Int, charsPerToken: Double): Int = ceil(chars / charsPerToken).toInt()

    /** [path] = fil actif, de la racine à la feuille. [countImages] false = le modèle ne lit pas les images (non envoyées). */
    fun usage(system: String?, path: List<Message>, countImages: Boolean = true): ContextUsage {
        val ratio = calibrate(system, path)
        fun estimate(messages: List<Message>) = messages.sumOf { cost(it, ratio, countImages) }

        val lastAnswer = path.lastOrNull()?.takeIf { it.role == Role.ASSISTANT && it.promptTokens != null }
        val measured = lastAnswer?.let { it.promptTokens!! + (it.completionTokens ?: 0) }

        // Le plus sûr: partir de la dernière mesure et n'estimer que ce qui a été ajouté depuis.
        val from = path.indexOfLast { it.isMeasured() }
        val untouched = from >= 0 && path.subList(0, from + 1).none { it.edited && it.updatedAt > path[from].updatedAt }
        val next = if (untouched && !path[from].edited) {
            path[from].promptTokens!! + cost(path[from], ratio, countImages) + estimate(path.drop(from + 1))
        } else {
            systemCost(system, ratio) + estimate(path)
        }
        return ContextUsage(measured, next, ratio)
    }

    private fun systemCost(system: String?, ratio: Double) =
        if (system.isNullOrBlank()) 0 else tokens(system.length, ratio) + MESSAGE_OVERHEAD

    private fun cost(m: Message, ratio: Double, countImages: Boolean): Int {
        val images = if (countImages) m.images.size * TOKENS_PER_IMAGE else 0
        return if (m.content.isEmpty() && images == 0) 0 else tokens(m.content.length, ratio) + images + MESSAGE_OVERHEAD
    }

    private fun Message.isMeasured() = role == Role.ASSISTANT && (promptTokens ?: 0) > 0

    private fun calibrate(system: String?, path: List<Message>): Double {
        for (i in path.indices.reversed()) {
            if (!path[i].isMeasured()) continue
            val sent = path.subList(0, i)
            if (sent.any { it.images.isNotEmpty() }) continue
            val chars = system.orEmpty().length + sent.sumOf { it.content.length }
            val tokens = path[i].promptTokens!! - (sent.size + 1) * MESSAGE_OVERHEAD
            if (tokens < MIN_CALIBRATION_TOKENS) continue
            return (chars.toDouble() / tokens).coerceIn(1.0, 8.0)
        }
        return DEFAULT_CHARS_PER_TOKEN
    }
}
