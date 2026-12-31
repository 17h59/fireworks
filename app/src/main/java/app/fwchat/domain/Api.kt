package app.fwchat.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

data class ApiMessage(
    val role: String,
    val content: String,
    val images: List<ApiImage> = emptyList(),
    /** Assistant: appels d'outils demandés pendant ce même tour. */
    val toolCalls: List<ToolCall> = emptyList(),
    /** Rôle « tool »: appel auquel ce message répond. */
    val toolCallId: String? = null,
    /** Réflexion renvoyée au modèle; seulement s'il l'exige entre deux appels d'outils. */
    val reasoning: String? = null,
)

data class ChatRequest(
    val model: String,
    /** Premier élément = system si le chat a un prompt système; jamais de system sinon. */
    val messages: List<ApiMessage>,
    val params: GenParams,
    /**
     * NanoGPT: niveau de raisonnement DÉJÀ adapté au modèle (voir `ReasoningEffortMapping`), envoyé tel quel;
     * null = non envoyé. Ignoré par les autres fournisseurs, qui lisent [params].
     */
    val reasoningEffort: String? = null,
    /** Vide = rien n'est ajouté à la requête. */
    val tools: List<ToolSpec> = emptyList(),
)

sealed interface StreamEvent {
    data class ReasoningDelta(val text: String) : StreamEvent
    data class ContentDelta(val text: String) : StreamEvent
    /** Le modèle veut utiliser des outils; envoyé une fois, complet, juste avant [Finish]. */
    data class ToolCalls(val calls: List<ToolCall>) : StreamEvent
    data class Usage(val promptTokens: Int?, val completionTokens: Int?, val reasoningTokens: Int?) : StreamEvent
    data class Finish(val reason: String?) : StreamEvent
}

sealed class FireworksException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized(msg: String) : FireworksException(msg)
    class InsufficientCredit(msg: String, val provider: Provider = Provider.FIREWORKS) : FireworksException(msg)
    /**
     * [concurrency] = limite de CONCURRENCE (Featherless) plutôt qu'un débit de requêtes.
     * [retryable] = false: le serveur dit qu'une relance ne servira à rien (NanoGPT, `failure.retryable`).
     */
    class RateLimited(
        msg: String, val retryAfterSeconds: Int?, val concurrency: Boolean = false, val retryable: Boolean = true,
    ) : FireworksException(msg)
    /** NanoGPT: clé refusée trop de fois, bloquée quelques minutes. Jamais relancé. */
    class KeyThrottled(msg: String, val retryAfterSeconds: Int?) : FireworksException(msg)
    /** NanoGPT: clé valide mais accès refusé (modèle non autorisé pour cette clé, etc.). */
    class Forbidden(msg: String, val provider: Provider) : FireworksException(msg)
    /** Featherless: modèle verrouillé (HuggingFace), il faut connecter son compte sur [url]. */
    class ModelGated(val url: String?, msg: String = "Modèle verrouillé") : FireworksException(msg)
    /** Modèle hors du plan (Featherless) ou de l'abonnement (NanoGPT) de l'utilisateur. */
    class ModelNotInPlan(msg: String, val provider: Provider = Provider.FEATHERLESS) : FireworksException(msg)
    /** Featherless: modèle froid (chargement long). */
    class ModelCold(msg: String) : FireworksException(msg)
    /** 503: capacité insuffisante pour ce modèle. */
    class NoCapacity(msg: String, val retryAfterSeconds: Int? = null) : FireworksException(msg)
    /** 404 / NOT_FOUND sur le modèle: déclenche un rechargement de la liste. */
    class ModelNotFound(msg: String) : FireworksException(msg)
    /** Le modèle n'accepte pas les images. */
    class ImageNotSupported(msg: String) : FireworksException(msg)
    /** Requête trop volumineuse (413, ou refusée avant l'envoi). */
    class RequestTooLarge(msg: String) : FireworksException(msg)
    class ContextLengthExceeded(msg: String) : FireworksException(msg)
    class Http(val code: Int, val body: String) : FireworksException("HTTP $code: $body")
    class Network(cause: Throwable) : FireworksException(cause.message ?: "Erreur réseau", cause)
}

/**
 * Client d'un fournisseur ([Provider]). Aucune dépendance Android.
 * Les erreurs sont des [FireworksException] (nom historique, valable pour tous les fournisseurs).
 */
interface ChatApi {
    val provider: Provider
    /** Modèles de chat utilisables (non-chat exclus). Pagination gérée. */
    suspend fun listModels(apiKey: String): List<ModelInfo>
    /** SSE. Le Flow se termine après [StreamEvent.Finish]; annuler la collecte ferme la connexion. */
    fun streamChat(apiKey: String, request: ChatRequest): Flow<StreamEvent>
    /** Plan de l'abonnement (Featherless seulement); null si le fournisseur n'en a pas. */
    suspend fun plan(apiKey: String): PlanInfo? = null
    /** Solde et abonnement (NanoGPT seulement); null si le fournisseur n'en expose pas. Lève si la clé est refusée. */
    suspend fun account(apiKey: String): AccountInfo? = null
}

/** Routeur Provider -> [ChatApi], utilisé par le moteur et le dépôt de modèles. */
class ProviderApis(private val apis: Map<Provider, ChatApi>) {
    operator fun get(provider: Provider): ChatApi =
        apis[provider] ?: throw IllegalStateException("Aucune API pour $provider")
    fun forModel(modelId: String): ChatApi = get(Provider.fromModelId(modelId))
}

sealed interface EngineEvent {
    data object Unauthorized : EngineEvent
    /** [chatId] = chat concerné (null = erreur globale). L'UI n'affiche que les erreurs du chat visible. */
    data class Error(val message: String, val chatId: String? = null) : EngineEvent
}

/**
 * Orchestre la génération. Tourne dans un scope applicatif: la génération survit à la navigation.
 * Toutes les méthodes sont non bloquantes (fire-and-forget); l'état se lit via les flows.
 */
interface ChatEngine {
    /** messageId -> texte live. Absent = pas en streaming (lire la DB). */
    val streaming: StateFlow<Map<String, StreamingText>>
    /** Ids des chats en cours de génération. */
    val generatingChats: StateFlow<Set<String>>
    /** Nombre de questions à part (/btw) en cours; elles ne sont pas dans [generatingChats]. */
    val asidesRunning: StateFlow<Int>
    val events: SharedFlow<EngineEvent>
    /** Chat -> nombre d'images anciennes non renvoyées lors de la dernière requête (trop lourde). Absent = aucune. */
    val droppedImages: StateFlow<Map<String, Int>>
    /** Chat -> avancement du compactage en cours (le chat est alors aussi dans [generatingChats]). */
    val compacting: StateFlow<Map<String, CompactionProgress>>

    /** Ajoute le message utilisateur à la fin du chemin actif puis génère. */
    fun send(chatId: String, text: String, images: List<String> = emptyList())
    /** Édition + renvoi: crée la branche (editUserAsBranch) puis génère. [images] null = celles du message d'origine. */
    fun editAndResend(userMessageId: String, newText: String, images: List<String>? = null)
    /** Nouvelle réponse alternative à ce message assistant (branche). */
    fun regenerate(assistantMessageId: String)
    /**
     * Résume le début de la conversation. [kind] null = le modèle choisit. [redo] = refait le dernier compactage du fil
     * depuis les messages d'origine. Un échec ou un Stop laisse tout en l'état.
     */
    fun compact(chatId: String, kind: CompactionKind? = null, redo: Boolean = false)
    /**
     * Question à part: la réponse arrive dans le flux et n'est enregistrée nulle part. Possible pendant une génération du
     * même chat. Arrêter la collecte arrête la requête; un échec est décrit dans [AsideUpdate.error].
     */
    fun aside(ask: AsideAsk): Flow<AsideUpdate>
    /** Interrompt: le texte déjà reçu est conservé (status INTERRUPTED). */
    fun stop(chatId: String)
}
