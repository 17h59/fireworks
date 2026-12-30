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

    /**
     * [path] = fil actif, de la racine à la feuille. [countImages] false = le modèle ne lit pas les images (non envoyées).
     * [compactions] = tous les compactages du chat: le dernier placé sur [path] remplace ce qui le précède.
     */
    fun usage(
        system: String?, path: List<Message>, countImages: Boolean = true, compactions: List<Compaction> = emptyList(),
    ): ContextUsage {
        val thread = Thread(system.orEmpty(), path, compactions.placedOn(path))
        val ratio = thread.calibrate()
        fun estimate(messages: List<Message>) = messages.sumOf { cost(it, ratio, countImages) }

        val current = thread.placed.lastOrNull()
        // Une mesure ne vaut que si la requête d'alors avait le même début que la prochaine.
        fun comparable(i: Int): Boolean {
            val then = thread.appliedAt(i)
            return then?.compaction?.id == current?.compaction?.id &&
                (then == null || then.compaction.updatedAt < path[i].measuredAt())
        }

        val last = path.lastIndex
        val measured = path.lastOrNull()?.takeIf { it.isMeasured() && comparable(last) }
            ?.let { it.promptTokens!! + (it.completionTokens ?: 0) }

        // Le plus sûr: partir de la dernière mesure et n'estimer que ce qui a été ajouté depuis.
        val start = (current?.anchorIndex ?: -1) + 1
        val from = path.indices.lastOrNull { path[it].isReusable() && comparable(it) && it >= start } ?: -1
        val untouched = from >= 0 && !path[from].edited &&
            path.subList(start, from).none { it.edited && it.updatedAt > path[from].updatedAt }
        val next = if (untouched) {
            path[from].promptTokens!! + cost(path[from], ratio, countImages) + estimate(path.drop(from + 1))
        } else {
            textCost(system.orEmpty().length, ratio) + estimate(path.drop(start)) +
                (current?.let { tokens(CompactionText.block(it.compaction).length, ratio) } ?: 0)
        }
        return ContextUsage(measured, next, ratio)
    }

    private fun textCost(chars: Int, ratio: Double) = if (chars == 0) 0 else tokens(chars, ratio) + MESSAGE_OVERHEAD

    fun cost(m: Message, ratio: Double, countImages: Boolean): Int {
        val images = if (countImages) m.images.size * TOKENS_PER_IMAGE else 0
        return if (m.content.isEmpty() && images == 0) 0 else tokens(m.content.length, ratio) + images + MESSAGE_OVERHEAD
    }

    private fun Message.isMeasured() = role == Role.ASSISTANT && (promptTokens ?: 0) > 0

    /** Avec une recherche web, les tokens lus comptent des pages qui ne seront pas renvoyées. */
    private fun Message.isReusable() = isMeasured() && web == null

    /** Instant de la réponse du serveur ([Message.updatedAt] bouge ensuite si le texte est modifié à la main). */
    private fun Message.measuredAt() = if (edited) createdAt else updatedAt

    private class Thread(val system: String, val path: List<Message>, val placed: List<PlacedCompaction>) {
        /** Compactage appliqué à la requête qui a produit la réponse [i]. */
        fun appliedAt(i: Int): PlacedCompaction? =
            placed.lastOrNull { it.anchorIndex < i && it.compaction.createdAt < path[i].measuredAt() }

        fun calibrate(): Double {
            for (i in path.indices.reversed()) {
                if (!path[i].isReusable()) continue
                val compaction = appliedAt(i)
                val sent = path.subList((compaction?.anchorIndex ?: -1) + 1, i)
                if (sent.any { it.images.isNotEmpty() }) continue
                val chars = system.length + sent.sumOf { it.content.length } +
                    (compaction?.let { CompactionText.block(it.compaction).length } ?: 0)
                val tokens = path[i].promptTokens!! - (sent.size + 1) * MESSAGE_OVERHEAD
                if (tokens < MIN_CALIBRATION_TOKENS) continue
                return (chars.toDouble() / tokens).coerceIn(1.0, 8.0)
            }
            return DEFAULT_CHARS_PER_TOKEN
        }
    }
}
