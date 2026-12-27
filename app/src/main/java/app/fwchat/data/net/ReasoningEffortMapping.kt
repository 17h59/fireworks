package app.fwchat.data.net

import app.fwchat.domain.ReasoningEffort
import kotlin.math.abs

/** Traduit le niveau global de l'app vers ceux qu'un modèle NanoGPT accepte (un niveau refusé donne une erreur 400). */
object ReasoningEffortMapping {
    private val RANKS = listOf("minimal", "low", "medium", "high", "xhigh", "max")

    /**
     * Valeur à envoyer, null = ne rien envoyer. « none » n'est jamais remplacé ni choisi à la place d'un autre niveau.
     * [supported]: null = inconnu (niveau envoyé tel quel, sauf « none »), vide = le modèle n'a pas ce réglage.
     * À égale distance, le niveau supérieur l'emporte.
     */
    fun resolve(effort: ReasoningEffort?, supported: List<String>?): String? {
        if (effort == null) return null
        if (effort == ReasoningEffort.NONE) return effort.api.takeIf { supported != null && it in supported }
        if (supported == null) return effort.api
        val wanted = RANKS.indexOf(effort.api)
        return RANKS.filter { it in supported }
            .minWithOrNull(compareBy({ abs(RANKS.indexOf(it) - wanted) }, { -RANKS.indexOf(it) }))
    }
}
