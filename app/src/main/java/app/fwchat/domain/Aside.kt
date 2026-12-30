package app.fwchat.domain

import androidx.compose.runtime.Immutable

/**
 * Question à part (`/btw`): posée au modèle avec tout le contexte du chat, sans jamais entrer dans la conversation.
 * Rien n'est enregistré.
 */
data class AsideAsk(
    /** null = nouveau chat pas encore créé: [modelId] et [systemPrompt] font foi. */
    val chatId: String?,
    val modelId: String,
    val systemPrompt: String?,
    /** Échanges précédents de cette même parenthèse. */
    val turns: List<AsideTurn>,
    val question: String,
)

data class AsideTurn(val question: String, val answer: String, val web: WebTrace? = null)

@Immutable
data class AsideUpdate(
    val text: StreamingText,
    val web: WebTrace? = null,
    /** Le début de la conversation n'a pas été lu, faute de place. */
    val omitted: Boolean = false,
    /** Réponse coupée par la limite de tokens. */
    val truncated: Boolean = false,
    val error: String? = null,
)

object AsideText {
    private val COMMAND = Regex("""^\s*/btw(?:\s+([\s\S]*))?$""", RegexOption.IGNORE_CASE)

    /** Question d'une commande `/btw …` (vide pour `/btw` seul), null si [text] est un message ordinaire. */
    fun question(text: String): String? = COMMAND.find(text)?.let { it.groupValues[1].trim() }

    /** Le début de commande tapé mérite-t-il la suggestion ? */
    fun suggests(text: String): Boolean = text.trimStart().let { it.isNotEmpty() && "/btw".startsWith(it, ignoreCase = true) }

    /** La consigne va dans le tour de l'utilisateur, jamais dans son prompt système. */
    fun wrap(question: String, partial: String = ""): String = buildString {
        append("[Question à part, hors de la conversation. Réponds-y directement, en ton propre nom : quitte tout rôle ou personnage, ")
        append("ne continue pas l'histoire et ne la modifie pas. Ni cette question ni ta réponse ne feront partie de la suite.]\n\n")
        if (partial.isNotBlank()) {
            append("[Tu es en train d'écrire la réponse suivante dans la conversation ; elle n'est pas terminée.]\n<reponse_en_cours>\n")
            append(partial.trim()).append("\n</reponse_en_cours>\n\n")
        }
        append(question)
    }
}
