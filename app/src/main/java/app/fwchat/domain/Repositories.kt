package app.fwchat.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import java.io.InputStream
import java.io.OutputStream

/** Implémenté par la couche data (Room). Voir docs/ARCHITECTURE.md pour la sémantique des branches. */
interface ChatRepository {
    /** query vide = tout. Recherche sur le titre, insensible à la casse et aux accents. Tri updatedAt desc. */
    fun observeChatSummaries(query: String): Flow<List<ChatSummary>>
    fun observeChat(chatId: String): Flow<Chat?>
    /** Chemin actif (racine -> feuille) en suivant selectedChildId, avec les frères de chaque nœud. */
    fun observeThread(chatId: String): Flow<List<ThreadItem>>

    suspend fun getChat(chatId: String): Chat?
    /** Chemin actif sans les infos de frères (pour construire une requête API). */
    suspend fun getActivePath(chatId: String): List<Message>
    suspend fun getMessage(messageId: String): Message?

    /** Crée un chat vide; le prompt système est copié (snapshot). */
    suspend fun createChat(modelId: String, systemPrompt: SystemPrompt?, params: GenParams): String
    suspend fun renameChat(chatId: String, title: String)
    suspend fun deleteChat(chatId: String)
    /** Change modèle et/ou paramètres. Ne touche JAMAIS au prompt système. */
    suspend fun updateChatSettings(chatId: String, modelId: String? = null, params: GenParams? = null)
    /** Clone le chemin actif de la racine jusqu'à [uptoMessageId] inclus dans un nouveau chat "Fork de <titre>". Retourne l'id du nouveau chat. */
    suspend fun fork(chatId: String, uptoMessageId: String): String

    /** Ajoute un message utilisateur enfant de [parentId] (null = racine), le sélectionne. Si le titre du chat est vide, le déduit du texte (« Image » sans texte). */
    suspend fun addUserMessage(chatId: String, parentId: String?, content: String, images: List<String> = emptyList()): Message
    /** Message assistant vide en status STREAMING, enfant de [parentId], sélectionné. */
    suspend fun addAssistantPlaceholder(chatId: String, parentId: String, modelId: String): Message
    /** Checkpoint pendant le streaming (appelé ~1/s). */
    suspend fun updateStreaming(messageId: String, content: String, reasoning: String?)
    suspend fun finishMessage(
        messageId: String, status: MessageStatus, finishReason: String?, error: String?,
        promptTokens: Int?, completionTokens: Int?, reasoningTokens: Int?,
    )
    /** Recherches et sources web d'une réponse. */
    suspend fun setWeb(messageId: String, web: WebTrace)
    /** Modifie le contenu sans créer de branche ni régénérer; edited = true. [images] null = inchangées. */
    suspend fun editInPlace(messageId: String, content: String, images: List<String>? = null)
    /** Édition d'un message utilisateur avec renvoi: nouveau frère (même parent), sélectionné. Retourne le nouveau message. [images] null = les mêmes. */
    suspend fun editUserAsBranch(messageId: String, newContent: String, images: List<String>? = null): Message
    /** Régénération: nouveau frère assistant (même parent) en STREAMING, sélectionné. */
    suspend fun addAssistantSibling(messageId: String, modelId: String): Message
    /** Sélectionne ce message parmi ses frères (flèches < >). */
    suspend fun selectSibling(messageId: String)
    /** Supprime le message et tout son sous-arbre; la sélection du parent retombe sur un frère restant. */
    suspend fun deleteSubtree(messageId: String)
    /** Tous les compactages du chat, toutes branches confondues: voir [placedOn]. */
    fun observeCompactions(chatId: String): Flow<List<Compaction>>
    suspend fun getCompactions(chatId: String): List<Compaction>
    /** Enregistre un résumé; remplace celui de la même ancre. Lève [IllegalArgumentException] si l'ancre n'existe plus. */
    suspend fun saveCompaction(anchorMessageId: String, kind: CompactionKind, summary: String, model: String): Compaction
    /** Modifie le texte d'un résumé (il redevient valable s'il était dépassé). */
    suspend fun editCompaction(id: String, summary: String)
    /** Annule un compactage: les messages d'origine repartent dans les requêtes. */
    suspend fun deleteCompaction(id: String)

    /** Lots de modifications `/btw` du chat, du plus récent au plus ancien. */
    fun observeEditBatches(chatId: String): Flow<List<EditBatch>> = flowOf(emptyList())
    /**
     * Modifie des messages et des résumés en une fois, en gardant de quoi annuler. Un texte qui n'est plus celui attendu,
     * ou un message en cours d'écriture, est laissé tel quel.
     */
    suspend fun applyEdits(chatId: String, request: String, partial: Boolean, edits: List<PlannedEdit>): AppliedEdits =
        throw UnsupportedOperationException()
    /** Rétablit les textes d'avant. Ceux qui ont encore changé depuis ne le sont que si [force]. */
    suspend fun undoEdits(editIds: List<String>, force: Boolean = false): UndoResult = throw UnsupportedOperationException()

    /** Au démarrage de l'app: les messages restés STREAMING (process tué) passent INTERRUPTED. */
    suspend fun recoverInterrupted()

    /** Supprime les fichiers d'images que plus aucun message n'utilise (au démarrage). */
    suspend fun cleanImages()

    /** Sauvegarde complète: archive ZIP (JSON + images), écrite en flux. Ne ferme pas [out]. */
    suspend fun exportBackup(out: OutputStream)
    /** Restaure une archive [exportBackup] ou une ancienne sauvegarde JSON. Lève [IllegalArgumentException] si invalide. */
    suspend fun importBackup(input: InputStream, replace: Boolean)
}

interface SystemPromptRepository {
    fun observeAll(): Flow<List<SystemPrompt>>
    suspend fun get(id: String): SystemPrompt?
    /** id vide = création. Retourne l'id. */
    suspend fun upsert(prompt: SystemPrompt): String
    suspend fun delete(id: String)
}

data class AppSettings(
    /** true si AU MOINS une clé API existe (sinon: onboarding). */
    val hasApiKey: Boolean,
    /** Modèle par défaut du fournisseur ACTIF. */
    val defaultModelId: String?,
    /** null = "Aucun prompt système" par défaut. */
    val defaultSystemPromptId: String?,
    /** Global: partagé par tous les fournisseurs. */
    val defaultParams: GenParams,
    val activeProvider: Provider = Provider.FIREWORKS,
    val providersWithKey: Set<Provider> = emptySet(),
    /** Modèle par défaut de chaque fournisseur. */
    val defaultModelIds: Map<Provider, String?> = emptyMap(),
    /** Filtre du sélecteur de modèle, partagé par tous les fournisseurs. */
    val modelFilter: ModelFilter = ModelFilter.ALL,
    /** Compacter après une réponse quand le contexte est presque plein. Un dépassement compacte toujours, même sans cela. */
    val autoCompact: Boolean = false,
    /** Le modèle peut chercher sur le web. */
    val webSearch: Boolean = false,
    /** L'utilisateur a accepté l'avis sur le service de recherche externe. */
    val webNoticeAccepted: Boolean = false,
)

interface SettingsRepository {
    val settings: Flow<AppSettings>
    /** Clé du fournisseur, stockée chiffrée (Android Keystore). */
    suspend fun apiKey(provider: Provider): String?
    /**
     * Enregistre (ou efface avec null) la clé du fournisseur. Si le fournisseur actif n'a pas de clé, [provider]
     * devient actif; effacer la clé du fournisseur actif bascule sur un autre qui a une clé.
     */
    suspend fun setApiKey(provider: Provider, key: String?)
    suspend fun setActiveProvider(provider: Provider)
    suspend fun setDefaultModel(provider: Provider, modelId: String?)
    suspend fun setDefaultSystemPrompt(promptId: String?)
    suspend fun setDefaultParams(params: GenParams)
    suspend fun setModelFilter(filter: ModelFilter)
    suspend fun setAutoCompact(enabled: Boolean)
    /** Activer vaut acceptation de l'avis (voir [AppSettings.webNoticeAccepted]). */
    suspend fun setWebSearch(enabled: Boolean)
}

/** Clé du fournisseur actif (raccourci). */
suspend fun SettingsRepository.activeApiKey(): String? =
    apiKey(settings.first().activeProvider)

interface ModelRepository {
    /** Modèles du fournisseur ACTIF (réactif à `activeProvider`), triés, émis dès le démarrage depuis le cache. */
    val models: Flow<List<ModelInfo>>
    /**
     * Modèles d'un fournisseur donné, triés. Featherless: disponibles sur le plan d'abord, puis par id (~7 500 entrées;
     * triés hors du thread principal: utiliser `searchModels` pour filtrer).
     */
    fun modelsFor(provider: Provider): Flow<List<ModelInfo>>
    /** Plan Featherless en cache (null = inconnu / pas de clé). */
    val plan: Flow<PlanInfo?>
    /** Recharge depuis l'API (null = fournisseur actif). Met à jour le cache. */
    suspend fun refresh(provider: Provider? = null): Result<Unit>
    /** Recharge le plan Featherless (cache + flux [plan]). */
    suspend fun refreshPlan(): Result<PlanInfo?>
    /** Recharge [provider] seulement si son cache est vide ou plus vieux que [maxAgeMs] et qu'une clé existe. */
    suspend fun refreshIfStale(provider: Provider, maxAgeMs: Long = DEFAULT_MAX_AGE_MS): Result<Unit>

    companion object {
        const val DEFAULT_MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}
