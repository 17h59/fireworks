package app.fwchat.domain

/** Ce que le résumé doit préserver. Voir [CompactionPrompts]. */
enum class CompactionKind(val label: String) { STORY("Histoire"), DISCUSSION("Discussion") }

/**
 * Résumé qui remplace, dans les requêtes seulement, les messages de la racine jusqu'à [anchorMessageId] inclus. Les
 * messages restent en base et visibles. Ne vaut que si l'ancre est sur le chemin actif; la plus basse l'emporte.
 */
data class Compaction(
    val id: String,
    val chatId: String,
    val anchorMessageId: String,
    val kind: CompactionKind,
    val summary: String,
    /** Modèle qui a écrit le résumé. */
    val model: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Un compactage placé sur un chemin: [anchorIndex] = position de son ancre. */
data class PlacedCompaction(val compaction: Compaction, val anchorIndex: Int, val stale: Boolean)

/** Compactages dont l'ancre est sur ce chemin (racine -> feuille), du plus haut au plus bas. */
fun List<Compaction>.placedOn(path: List<Message>): List<PlacedCompaction> {
    if (isEmpty()) return emptyList()
    val index = HashMap<String, Int>(path.size * 2)
    path.forEachIndexed { i, m -> index[m.id] = i }
    return mapNotNull { c ->
        val at = index[c.anchorMessageId] ?: return@mapNotNull null
        // Un message résumé a été modifié sur place depuis: le résumé peut contredire le texte actuel.
        val stale = (0..at).any { path[it].edited && path[it].updatedAt > c.updatedAt }
        PlacedCompaction(c, at, stale)
    }.sortedWith(compareBy({ it.anchorIndex }, { it.compaction.createdAt }))
}

/** [done] étapes terminées sur [total]. */
data class CompactionProgress(val done: Int, val total: Int)

/** Échec d'un compactage; [message] est lisible par l'utilisateur et l'ancien état est intact. */
class CompactionException(message: String, cause: Throwable? = null) : Exception(message, cause)

object CompactionText {
    /** Bloc placé au début du premier message utilisateur conservé (pas de message système de plus: certains modèles les refusent). */
    fun block(c: Compaction): String {
        val style = if (c.kind == CompactionKind.STORY) {
            " Continue l'histoire sans rupture : mêmes faits, même personne, même temps, même style ; " +
                "imite les extraits cités, ne les recopie pas."
        } else ""
        return "[Résumé du début de cette conversation, dont les messages ne sont plus joints. C'est ta mémoire de ce qui " +
            "s'est passé, pas un message de l'utilisateur : tiens-en compte sans le mentionner ni y répondre.$style]\n" +
            "<resume_du_debut>\n${c.summary.trim()}\n</resume_du_debut>\n\n[Suite de la conversation]\n\n"
    }

    /** Réflexion écrite dans le texte par certains modèles, retirée du résumé. */
    private val THINK = Regex("^\\s*<think(?:ing)?>.*?</think(?:ing)?>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val STORY_HEADING = Regex("^[#* ]+(?:trame|personnages|sc[èe]ne|plot|characters|current scene)", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private val TYPE = Regex("^[\\s*#`]*TYPE\\s*:?[\\s*]*:?\\s*(HISTOIRE|DISCUSSION)[\\s*`.]*(?:\\n|$)", RegexOption.IGNORE_CASE)

    /**
     * Sépare le type annoncé (1re ligne « TYPE: … ») du résumé. [wanted] non nul = type imposé. null = réponse
     * inexploitable (vide, ou sans rubriques: un refus, ou la suite de l'histoire au lieu d'un résumé).
     */
    fun parse(answer: String, wanted: CompactionKind?): Pair<CompactionKind, String>? {
        val text = answer.replace(THINK, "").trim()
        val type = TYPE.find(text)
        val body = (if (type != null) text.substring(type.range.last + 1) else text).trim()
        val headings = body.lineSequence().count { it.startsWith("#") || (it.startsWith("**") && it.trimEnd(' ', ':').endsWith("**")) }
        if (headings < 2) return null
        val announced = type?.groupValues?.get(1)?.let { if (it.equals("HISTOIRE", true)) CompactionKind.STORY else CompactionKind.DISCUSSION }
        // Première ligne oubliée: le plan suivi dit lequel des deux types a été choisi.
        val guessed = if (STORY_HEADING.containsMatchIn(body)) CompactionKind.STORY else CompactionKind.DISCUSSION
        return (wanted ?: announced ?: guessed) to body
    }
}

/** Limites d'une requête. [context] = tokens lus + écrits acceptés par le modèle (borné par le plan). */
object ContextBudget {
    private const val DEFAULT_OUTPUT = 8192

    /** Place minimale à laisser à la réponse. Le max_tokens réglé (16 384 par défaut) serait absurde sur 32k. */
    fun reserve(context: Int, maxTokens: Int?): Int = minOf(maxTokens ?: DEFAULT_OUTPUT, DEFAULT_OUTPUT, context / 8)

    /** L'estimation n'est pas exacte. */
    private fun margin(prompt: Int) = 32 + prompt / 50

    fun overflows(prompt: Int, context: Int, maxTokens: Int?): Boolean =
        context > 0 && prompt + margin(prompt) + reserve(context, maxTokens) > context

    /** max_tokens ramené à la place restante; inchangé si le contexte est inconnu ou si tout tient. */
    fun clampOutput(prompt: Int, context: Int, maxTokens: Int?): Int? {
        if (context <= 0 || maxTokens == null) return maxTokens
        val left = context - prompt - margin(prompt)
        return minOf(maxTokens, maxOf(left, minOf(256, context / 8)))
    }

    /** Limite annoncée dans une erreur du serveur (« maximum context length is 32768 tokens »), null sinon. */
    fun limitIn(error: String?): Int? =
        error?.let { LIMIT.find(it) }?.groupValues?.get(1)?.filter { it.isDigit() }?.toIntOrNull()?.takeIf { it >= 1024 }

    private val LIMIT = Regex("(?:max|limit)[^0-9]{0,60}?(\\d[\\d,]{3,9})", RegexOption.IGNORE_CASE)
}

object CompactionPlanner {
    /** Échanges complets toujours gardés mot pour mot: ils portent la prose. */
    const val KEPT_EXCHANGES = 2

    /** Part du contexte à partir de laquelle le compactage automatique se déclenche. */
    const val AUTO_THRESHOLD = 0.8

    /**
     * Position du premier message conservé si on garde [keep] échanges complets (question + réponse) à la fin de [path];
     * un message utilisateur final sans réponse est toujours conservé en plus. null = rien de nouveau à résumer après
     * [covered] (position de la dernière ancre, -1 = aucune).
     */
    fun cut(path: List<Message>, keep: Int, covered: Int = -1): Int? {
        val pending = path.lastOrNull()?.role == Role.USER
        var cut = if (pending) path.lastIndex else path.size
        var left = keep
        var i = cut - 1
        var answered = false
        while (left > 0 && i >= 0) {
            val m = path[i]
            if (m.role == Role.ASSISTANT) {
                if (m.content.isNotBlank()) answered = true
            } else {
                cut = i
                if (answered) left--
                answered = false
            }
            i--
        }
        if (left > 0) return null
        return cut.takeIf { it in 1..path.lastIndex && it - 1 > covered }
    }

    /**
     * Coupe à appliquer: deux échanges gardés, moins seulement si [fits] dit qu'ils ne tiennent pas. [force] = il faut
     * libérer de la place à tout prix (requête trop longue).
     */
    fun plan(path: List<Message>, covered: Int, force: Boolean, fits: (cut: Int) -> Boolean): Int? {
        var last: Int? = null
        for (keep in KEPT_EXCHANGES downTo 0) {
            val cut = cut(path, keep, covered)
            if (cut == null) {
                if (force) continue else return last
            }
            last = cut
            if (fits(cut)) return cut
        }
        return last
    }

    /**
     * Longueur visée du résumé, en tokens, pour [source] tokens de messages et un résumé précédent de [previous] tokens
     * (repris en entier tant qu'il reste de la place: ses faits ne doivent pas s'user à chaque fusion). [context] 0 = inconnu.
     */
    fun summaryTokens(context: Int, source: Int, previous: Int = 0): Int {
        val byContext = if (context > 0) context / 8 else 4000
        return minOf(byContext, 10_000, maxOf(600, minOf(source, 1_000_000) / 2 + previous * 5 / 4)).coerceAtLeast(400)
    }
}
