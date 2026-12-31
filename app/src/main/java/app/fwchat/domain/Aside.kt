package app.fwchat.domain

import androidx.compose.runtime.Immutable

/**
 * Question à part (`/btw`): posée au modèle avec tout le contexte du chat, sans jamais entrer dans la conversation.
 * Rien n'est enregistré, sauf les modifications de messages que l'utilisateur demande ([EditBatch]).
 */
data class AsideAsk(
    /** null = nouveau chat pas encore créé: [modelId] et [systemPrompt] font foi. */
    val chatId: String?,
    val modelId: String,
    val systemPrompt: String?,
    /** Échanges précédents de cette même parenthèse. */
    val turns: List<AsideTurn>,
    val question: String,
    /** Demandé juste avant d'enregistrer des modifications: false = l'utilisateur vient d'arrêter. */
    val mayApply: () -> Boolean = { true },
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
    /** Messages de la conversation modifiés à la demande de l'utilisateur. */
    val edits: AsideEdits? = null,
    /** Messages dont la modification est prête, mais pas encore enregistrée. */
    val pending: Int = 0,
)

object AsideText {
    private val COMMAND = Regex("""^\s*/btw(?:\s+([\s\S]*))?$""", RegexOption.IGNORE_CASE)

    /** Question d'une commande `/btw …` (vide pour `/btw` seul), null si [text] est un message ordinaire. */
    fun question(text: String): String? = COMMAND.find(text)?.let { it.groupValues[1].trim() }

    /** Le début de commande tapé mérite-t-il la suggestion ? */
    fun suggests(text: String): Boolean = text.trimStart().let { it.isNotEmpty() && "/btw".startsWith(it, ignoreCase = true) }

    /**
     * La consigne va dans le tour de l'utilisateur, jamais dans son prompt système. [editable] = nombre de messages que
     * le modèle peut modifier avec ses outils, 0 = aucun.
     */
    fun wrap(question: String, partial: String = "", editable: Int = 0): String = buildString {
        append("[Question à part, hors de la conversation. Réponds-y directement, en ton propre nom : quitte tout rôle ou personnage, ")
        append("ne continue pas l'histoire")
        append(if (editable > 0) ". " else " et ne la modifie pas. ")
        append("Ni cette question ni ta réponse ne feront partie de la suite.")
        if (editable > 0) {
            append(" Tu peux aussi corriger les messages déjà écrits (numérotés de 1, le plus ancien, à $editable) avec tes outils, ")
            append("mais seulement si l'utilisateur demande ici un changement dans la conversation. Dans ce cas, fais-le tout de suite, ")
            append("sans demander confirmation : il a un bouton pour annuler. Sinon, réponds sans rien modifier.")
        }
        append("]\n\n")
        if (partial.isNotBlank()) {
            append("[Tu es en train d'écrire la réponse suivante dans la conversation ; elle n'est pas terminée")
            append(if (editable > 0) " et ne peut pas être modifiée pour l'instant" else "").append(".]\n<reponse_en_cours>\n")
            append(partial.trim()).append("\n</reponse_en_cours>\n\n")
        }
        append(question)
    }

    private val CHANGE = Regex(
        "\\b(modifi|corrig|enl[eè]v|retir|supprim|remplac|chang|r[eé][eé]?cri|vire|virer|efface|ajout|renomm|raccourci|rallong|repren|transform|" +
            "adapt|harmonis|rends|mets|mettre|met |remet|fais en sorte|arrange|r[eè]gl|r[eé]par|coh[eé]ren|chronolog|doit|doivent|devrai|faudrait|faut|veux|voudrai|aimerai|" +
            "plut[oô]t|sans |partout|au lieu|edit|[eé]dit|fix|remove|delete|rewrite|replace|change|should)",
        RegexOption.IGNORE_CASE,
    )
    private val AGREES = Regex("^\\s*(oui|ok|okay|d.accord|vas.?y|fais|go|yes|parfait|refais|continue|recommence)\\b", RegexOption.IGNORE_CASE)

    /**
     * La demande peut-elle viser un changement dans la conversation ? Volontairement large: sert à éviter un appel inutile
     * aux modèles sans outils, et à ne pas laisser une page web provoquer une modification que personne n'a demandée.
     */
    fun mayAskChange(question: String, followUp: Boolean = false): Boolean =
        CHANGE.containsMatchIn(question) || (followUp && AGREES.containsMatchIn(question))
}
