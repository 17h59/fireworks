package app.fwchat.domain

import kotlinx.serialization.Serializable

/** Le prompt système n'est PAS un message: il est figé dans [Chat]. */
enum class Role { USER, ASSISTANT }

enum class MessageStatus { COMPLETE, STREAMING, INTERRUPTED, ERROR }

enum class ReasoningEffort(val api: String) {
    NONE("none"), LOW("low"), MEDIUM("medium"), HIGH("high"), MAX("max")
}

/** Famille de modèles, déduite de l'id du modèle. Sert aux modèles de prompt et à l'affichage. */
enum class PromptFamily(val label: String) {
    GLM("GLM (Z.ai)"), DEEPSEEK("DeepSeek"), QWEN("Qwen"), KIMI("Kimi"),
    GPT_OSS("gpt-oss"), MINIMAX("MiniMax"), NEMOTRON("Nemotron"), OTHER("Autre");

    companion object {
        fun fromModelId(id: String): PromptFamily {
            val s = id.lowercase()
            return when {
                "glm" in s -> GLM
                "deepseek" in s -> DEEPSEEK
                "qwen" in s -> QWEN
                "kimi" in s -> KIMI
                "gpt-oss" in s -> GPT_OSS
                "minimax" in s -> MINIMAX
                "nemotron" in s -> NEMOTRON
                else -> OTHER
            }
        }
    }
}

/** Paramètres de génération. null = non envoyé (défaut du modèle). */
@Serializable
data class GenParams(
    val temperature: Double? = null,
    val topP: Double? = null,
    val topK: Int? = null,
    val minP: Double? = null,
    val maxTokens: Int? = null,
    val stop: List<String> = emptyList(),
    val frequencyPenalty: Double? = null,
    val presencePenalty: Double? = null,
    val repetitionPenalty: Double? = null,
    val seed: Long? = null,
    val reasoningEffort: ReasoningEffort? = null,
)

object AppDefaults {
    /** Les modèles à raisonnement consomment max_tokens: valeur généreuse par défaut. */
    val GEN_PARAMS = GenParams(maxTokens = 16384)
    const val MODEL_ID_PREFIX = "accounts/fireworks/models/"
}

data class ModelInfo(
    /** Id complet, ex: accounts/fireworks/models/glm-5p3 ou Qwen/Qwen3-4B (Featherless). */
    val id: String,
    val displayName: String,
    /** 0 = inconnu. Pour Featherless, le contexte effectif est borné par le plan: voir [effectiveContextLength]. */
    val contextLength: Int,
    val supportsImageInput: Boolean,
    val supportsTools: Boolean,
    /** Featherless: modèle HuggingFace verrouillé (compte HF à connecter sur featherless.ai). */
    val gated: Boolean = false,
    /**
     * Featherless: null = inconnu (pas de clé lors du chargement). NanoGPT: true = inclus dans l'abonnement actif,
     * false = refusé (hors abonnement, et la clé n'a pas le droit de payer à l'usage), null = inconnu ou à l'usage.
     */
    val availableOnPlan: Boolean? = null,
    /** Featherless: coût de concurrence (le plan offre N unités simultanées). */
    val concurrencyCost: Int? = null,
    /** Prix annoncé par l'API du fournisseur (NanoGPT). null = non fourni: voir [ModelPricing] pour Fireworks. */
    val price: ModelPrice? = null,
    /** NanoGPT: niveaux de raisonnement acceptés. Vide = aucun réglage, null = inconnu. */
    val reasoningEfforts: List<String>? = null,
    /** NanoGPT: modèle couvert par l'abonnement (que l'utilisateur en ait un ou non). */
    val inSubscription: Boolean = false,
    /** NanoGPT: l'API range ce modèle dans la catégorie « Uncensored ». Ailleurs, seul le nom renseigne: voir [uncensored]. */
    val taggedUncensored: Boolean = false,
) {
    val provider: Provider get() = Provider.fromModelId(id)
    val family: PromptFamily get() = PromptFamily.fromModelId(id)
    val shortId: String get() = shortModelName(id)
    /** NanoGPT: utilisable sans frais avec l'abonnement actif de l'utilisateur. */
    val includedInPlan: Boolean get() = provider == Provider.NANOGPT && availableOnPlan == true
    /** Non censuré, d'après l'API si elle le dit, sinon d'après le nom ([UncensoredNames]): indicatif. */
    val uncensored: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
        taggedUncensored || UncensoredNames.matches(apiModelId(id)) || UncensoredNames.matches(displayName)
    }
    /** Clé de recherche en minuscules, calculée une fois (recherche rapide sur ~7 500 modèles). */
    val searchKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) { (apiModelId(id) + " " + displayName).lowercase() }
}

/**
 * Reconnaît les modèles « non censurés » à leur nom: aucune API ne l'indique de façon générale. Termes consacrés par
 * leurs auteurs (abliterated, heretic…); les mots seulement évocateurs (dark, evil, toxic, jailbreak) n'en font pas partie.
 */
object UncensoredNames {
    private val terms = Regex(
        "uncensor|uncens(?![a-z])|ablit|ablated|obliterat|heretic|decensor|unfilter|derestrict|unrestrict|" +
            "josiefied|dolphin|venice|darkidol|norefus|unshackl|unhinged|amoral|jailbroken|lewd|" +
            "(?<![a-z0-9])(?:unc|nsfw)(?![a-z0-9])",
        RegexOption.IGNORE_CASE,
    )
    // Variantes modérées par le fournisseur, et noms d'animaux tirés au hasard par Gensyn (« soaring_whiskered_dolphin »).
    private val exclusions = Regex("cybersecurity|gensyn", RegexOption.IGNORE_CASE)

    fun matches(name: String): Boolean = terms.containsMatchIn(name) && !exclusions.containsMatchIn(name)
}

/** Filtre du sélecteur de modèle. */
enum class ModelFilter(val label: String) {
    ALL("Tous"), UNCENSORED("Non censurés"), STANDARD("Standard");

    fun accepts(m: ModelInfo): Boolean = when (this) {
        ALL -> true
        UNCENSORED -> m.uncensored
        STANDARD -> !m.uncensored
    }
}

/** Contexte utilisable: borné par le plan quand il est connu. 0 = inconnu. */
fun ModelInfo.effectiveContextLength(plan: PlanInfo?): Int {
    val max = plan?.maxContextLength ?: return contextLength
    return if (contextLength <= 0) max else minOf(contextLength, max)
}

/** Garde les modèles dont l'id/le nom contient tous les mots de [query] (insensible à la casse). Vide = tout. */
fun List<ModelInfo>.searchModels(query: String, limit: Int = Int.MAX_VALUE): List<ModelInfo> {
    val terms = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    if (terms.isEmpty()) return if (limit >= size) this else take(limit)
    val out = ArrayList<ModelInfo>()
    for (m in this) {
        val key = m.searchKey
        if (terms.all { it in key }) {
            out += m
            if (out.size >= limit) break
        }
    }
    return out
}

data class SystemPrompt(
    val id: String,
    val name: String,
    val text: String,
    val family: PromptFamily?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class Chat(
    val id: String,
    /** Vide = pas encore titré (l'UI affiche "Nouveau chat"). Rempli auto au 1er message utilisateur. */
    val title: String,
    val modelId: String,
    /** Snapshot figé à la création. null = aucun prompt système. Jamais modifié ensuite. */
    val systemPromptName: String?,
    val systemPromptText: String?,
    val params: GenParams,
    /** Racine sélectionnée parmi les messages sans parent (plusieurs si le 1er message a été édité en branche). */
    val selectedRootId: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class ChatSummary(
    val id: String,
    val title: String,
    val modelId: String,
    val updatedAt: Long,
    val messageCount: Int,
)

data class Message(
    val id: String,
    val chatId: String,
    val parentId: String?,
    val role: Role,
    val content: String,
    /** Texte de réflexion (thinking), assistant uniquement. */
    val reasoning: String?,
    /** Enfant actuellement sélectionné (mémorise la branche active sous ce nœud). */
    val selectedChildId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    /** Modèle ayant généré (assistant). */
    val modelId: String?,
    val status: MessageStatus,
    val finishReason: String?,
    val error: String?,
    /** true si modifié à la main (en place). */
    val edited: Boolean,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val reasoningTokens: Int?,
    /** Images jointes (message utilisateur), dans l'ordre: noms dans [ImageStore]. */
    val images: List<String> = emptyList(),
    /** Recherches web faites pour cette réponse (assistant), null = aucune. */
    val web: WebTrace? = null,
)

/** Un message du chemin actif + ses frères (pour les flèches < 2/3 >). */
data class ThreadItem(
    val message: Message,
    /** Ids de tous les frères (y compris ce message), triés par createdAt. */
    val siblingIds: List<String>,
) {
    val siblingIndex: Int get() = siblingIds.indexOf(message.id)
    val siblingCount: Int get() = siblingIds.size
}

/** Texte en cours de streaming, tenu en mémoire (la DB n'est mise à jour que par checkpoints). */
data class StreamingText(
    val content: String,
    val reasoning: String,
    /** Action en cours (« Recherche : … »), null = le modèle écrit ou réfléchit. */
    val status: String? = null,
)
