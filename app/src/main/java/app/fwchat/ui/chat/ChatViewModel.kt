package app.fwchat.ui.chat

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fwchat.data.net.ImagePlanner
import app.fwchat.domain.AppDefaults
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideTurn
import app.fwchat.domain.EditBatch
import app.fwchat.domain.Chat
import app.fwchat.domain.ChatEngine
import app.fwchat.domain.ChatRepository
import app.fwchat.domain.Compaction
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.CompactionPlanner
import app.fwchat.domain.CompactionProgress
import app.fwchat.domain.ContextEstimator
import app.fwchat.domain.ContextUsage
import app.fwchat.domain.GenParams
import app.fwchat.domain.ImageStore
import app.fwchat.domain.ModelFilter
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelRepository
import app.fwchat.domain.PlacedCompaction
import app.fwchat.domain.PlanInfo
import app.fwchat.domain.placedOn
import app.fwchat.domain.Provider
import app.fwchat.domain.SettingsRepository
import app.fwchat.domain.StreamingText
import app.fwchat.domain.SystemPrompt
import app.fwchat.domain.SystemPromptRepository
import app.fwchat.domain.ThreadItem
import app.fwchat.domain.effectiveContextLength
import app.fwchat.ui.markdown.SelectionRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.fwchat.ui.common.modelWarning
import java.time.ZonedDateTime

/** Ce que l'écran affiche. Les textes en cours de streaming n'y sont PAS: voir [ChatViewModel.streaming]. */
@Immutable
data class ChatUiState(
    val chatId: String?,
    val isDraft: Boolean,
    /** false tant que le chat (ou les valeurs par défaut du brouillon) n'est pas chargé. */
    val loaded: Boolean = false,
    /** Chat supprimé (ou introuvable) alors qu'on l'affichait. */
    val notFound: Boolean = false,
    /** La lecture du chat a échoué (ex. base illisible, ligne trop grosse): afficher un message, pas planter. */
    val loadError: Boolean = false,
    /** Vide = « Nouveau chat ». */
    val title: String = "",
    val modelId: String? = null,
    /** false si le modèle du chat n'est plus dans la liste (et que la liste est chargée). */
    val modelAvailable: Boolean = true,
    /** Modèles du fournisseur ACTIF (liste du sélecteur). Le modèle du chat peut venir d'un autre fournisseur. */
    val models: List<ModelInfo> = emptyList(),
    /** Fiche du modèle courant (prix, niveaux de raisonnement), null si absente de la liste. */
    val modelInfo: ModelInfo? = null,
    val activeProvider: Provider = Provider.FIREWORKS,
    val providersWithKey: Set<Provider> = emptySet(),
    /** Plan Featherless en cache (contexte effectif dans le sélecteur). */
    val plan: PlanInfo? = null,
    val modelFilter: ModelFilter = ModelFilter.ALL,
    val prompts: List<SystemPrompt> = emptyList(),
    /** Brouillon: id (bibliothèque) du prompt choisi, null = aucun. */
    val selectedPromptId: String? = null,
    /** Nom du prompt (brouillon: choisi; chat existant: snapshot figé). null = aucun. */
    val promptName: String? = null,
    /** Texte du prompt: pour un chat existant, le snapshot figé (jamais modifiable). */
    val promptText: String? = null,
    val promptLocked: Boolean = false,
    val params: GenParams = AppDefaults.GEN_PARAMS,
    val thread: List<ThreadItem> = emptyList(),
    val generating: Boolean = false,
    val editingMessageId: String? = null,
    val thinkingOverrides: Map<String, ThinkingMode> = emptyMap(),
    val canSend: Boolean = false,
    /** Paramètres par défaut globaux (Réglages): sert à signaler un chat aux paramètres personnalisés. */
    val defaultParams: GenParams = AppDefaults.GEN_PARAMS,
    /** Prompt système par défaut (Réglages), null = aucun. */
    val defaultPromptId: String? = null,
    /** Images du message en cours de rédaction. */
    val draftImages: DraftImagesState = DraftImagesState(),
    /** Images du fil trop anciennes pour tenir dans la dernière requête. */
    val droppedImages: Int = 0,
    /** Place prise par le fil dans le contexte; null = rien à mesurer (nouveau chat, fil en cours de chargement). */
    val usage: ContextUsage? = null,
    /** Compactage qui s'applique au fil affiché. */
    val compaction: PlacedCompaction? = null,
    val compacting: CompactionProgress? = null,
    val autoCompact: Boolean = false,
    val webSearch: Boolean = false,
    val webNoticeAccepted: Boolean = false,
) {
    /** Reste-t-il quelque chose à résumer (hors des deux derniers échanges)? */
    val canCompact: Boolean
        get() = !generating && !isDraft &&
            CompactionPlanner.cut(thread.map { it.message }, CompactionPlanner.KEPT_EXCHANGES, compaction?.anchorIndex ?: -1) != null

    /** Contexte utilisable du modèle courant, 0 = inconnu. */
    val contextLimit: Int
        get() = modelInfo?.let { it.effectiveContextLength(plan.takeIf { _ -> it.provider == Provider.FEATHERLESS }) } ?: 0

    /** Le modèle lit-il les images? null = fiche inconnue (liste non chargée). */
    val vision: Boolean? get() = modelInfo?.supportsImageInput
    val threadImages: Int get() = thread.sumOf { it.message.images.size }
    /** Les images du brouillon n'empêchent pas l'envoi. Fiche inconnue: on laisse le serveur trancher. */
    val imagesSendable: Boolean
        get() = !draftImages.busy && (draftImages.names.isEmpty() || (vision != false && !draftImages.tooHeavy))
}

sealed interface ChatUiEvent {
    /**
     * Chat créé (1er envoi d'un brouillon, [fromDraft] = true: l'écran peut alors vider son champ) ou fork:
     * la coque navigue (onChatCreated).
     */
    data class OpenChat(val chatId: String, val fromDraft: Boolean = false) : ChatUiEvent
    data class CopyText(val text: String, val confirmation: String) : ChatUiEvent
    data class Notice(val message: String) : ChatUiEvent
    data object ScrollToBottom : ChatUiEvent
}

/** Message de snackbar pour un événement du moteur. */
sealed interface EngineNotice {
    data object Unauthorized : EngineNotice
    data class Message(val text: String) : EngineNotice
}

/**
 * ViewModel de l'écran de chat. [chatId] null = brouillon en mémoire (rien en base avant le 1er envoi).
 *
 * @param appScope scope applicatif (facultatif): les écritures déclenchées ici (création du chat, réglages)
 *   y survivent à la fermeture de l'écran; par défaut `viewModelScope`.
 */
class ChatViewModel(
    private val chats: ChatRepository,
    private val prompts: SystemPromptRepository,
    private val settings: SettingsRepository,
    private val models: ModelRepository,
    private val engine: ChatEngine,
    val chatId: String?,
    appScope: CoroutineScope? = null,
    private val paramsDebounceMs: Long = 400,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
    imageStore: ImageStore? = null,
    planner: ImagePlanner? = null,
) : ViewModel() {

    private val scope: CoroutineScope = appScope ?: viewModelScope

    // ---- sources locales
    private val draft = MutableStateFlow(ChatDraft(modelId = null, prompt = null, params = AppDefaults.GEN_PARAMS))
    private val draftMeta = MutableStateFlow(DraftMeta(ready = chatId != null, sending = false))
    private val localParams = MutableStateFlow<GenParams?>(null)
    private val thinking = MutableStateFlow<Map<String, ThinkingMode>>(emptyMap())
    private val editing = MutableStateFlow<String?>(null)

    private data class DraftMeta(val ready: Boolean, val sending: Boolean)

    private sealed interface ChatLoad {
        data object Loading : ChatLoad
        data class Loaded(val chat: Chat?) : ChatLoad
        data object Failed : ChatLoad
    }

    private val chatLoad: StateFlow<ChatLoad> =
        (if (chatId == null) flowOf(ChatLoad.Loaded(null)) else chats.observeChat(chatId).map { ChatLoad.Loaded(it) as ChatLoad })
            // Une exception SQLite (ligne trop grosse pour la CursorWindow…) ne doit pas faire tomber le viewModelScope.
            .catch { emit(ChatLoad.Failed) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, if (chatId == null) ChatLoad.Loaded(null) else ChatLoad.Loading)

    private val threadFailed = MutableStateFlow(false)

    /**
     * Fil de messages. Chaque checkpoint de la base (1/s pendant un streaming) re-émet tout le fil: on réutilise les
     * instances inchangées et on supprime les émissions identiques ([ThreadDiff]: ignore content/reasoning/updatedAt
     * d'un message en STREAMING, dont le texte vient de `engine.streaming`).
     */
    private val threadFlow: Flow<List<ThreadItem>> =
        if (chatId == null) {
            flowOf(emptyList())
        } else {
            var previous: List<ThreadItem> = emptyList()
            chats.observeThread(chatId)
                .map { next -> ThreadDiff.stabilize(previous, next).also { previous = it } }
                .distinctUntilChanged()
                .catch {
                    threadFailed.value = true
                    emit(emptyList())
                }
        }

    private val generatingFlow: Flow<Boolean> =
        engine.generatingChats.map { chatId != null && chatId in it }

    private val modelsFlow = models.models

    /** Id du modèle courant (brouillon ou chat chargé): son fournisseur peut différer du mode actif. */
    private val currentModelId: Flow<String?> = combine(draft, chatLoad) { d, load ->
        if (chatId == null) d.modelId else (load as? ChatLoad.Loaded)?.chat?.modelId
    }.distinctUntilChanged()

    /** null = écran sans images (tests). */
    val images: DraftImages? = if (imageStore == null || planner == null) null else {
        DraftImages(imageStore, planner, viewModelScope, currentModelId.map { it?.let(Provider::fromModelId) }, ::notice)
    }

    /** Liste du fournisseur DU MODÈLE courant (« modèle disponible »); à défaut, celle du fournisseur actif. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val ownerModelsFlow: Flow<List<ModelInfo>> = currentModelId
        .map { id -> id?.let { Provider.fromModelId(it) } }
        .distinctUntilChanged()
        .flatMapLatest { p -> if (p == null) models.models else models.modelsFor(p) }
    private val promptsFlow = prompts.observeAll()

    /** Texte live des messages en cours: lu directement par la liste (ne recompose que le message concerné). */
    val streaming: StateFlow<Map<String, StreamingText>> get() = engine.streaming

    /** Événements du moteur (clé API invalide, erreurs): l'écran visible les affiche en snackbar. */
    val engineNotices: Flow<EngineNotice> get() = engine.events.mapNotNull { event ->
        val notice = event.noticeFor(chatId)
        // Une erreur de génération déjà visible dans le bloc d'erreur du fil n'est pas répétée en snackbar.
        if (notice is EngineNotice.Message && isShownInline(notice.text)) null else notice
    }

    private suspend fun isShownInline(text: String): Boolean {
        val id = chatId ?: return false
        return try {
            ErrorKinds.isShownInline(text, chats.getActivePath(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Copie du brouillon de saisie: survit aux changements de configuration quand le texte est trop gros pour
     * `rememberSaveable` (voir [BoundedTextSaver]). Pas un état observable: l'écran reste propriétaire du champ.
     */
    var draftBackup: String = ""

    private val eventChannel = Channel<ChatUiEvent>(Channel.BUFFERED)
    val events: Flow<ChatUiEvent> = eventChannel.receiveAsFlow()

    val state: StateFlow<ChatUiState> = run {
        val core = combine(draft, draftMeta, chatLoad, threadFlow, generatingFlow) { d, meta, load, thread, gen ->
            Core(d, meta, load, thread, gen)
        }
        val modelLists = combine(modelsFlow, ownerModelsFlow, models.plan) { active, owner, plan ->
            ModelLists(active, owner, plan)
        }
        val extras = combine(modelLists, promptsFlow, localParams, thinking, editing) { m, p, lp, th, ed ->
            Extras(m, p, lp, th, ed)
        }
        // Valeurs par défaut globales (réglages): une panne de lecture ne doit jamais casser l'écran.
        val defaults = settings.settings
            .map { Defaults(it.defaultParams, it.defaultSystemPromptId, it.activeProvider, it.providersWithKey, it.modelFilter, it.autoCompact, it.webSearch, it.webNoticeAccepted) }
            .distinctUntilChanged()
            .catch { emit(Defaults(AppDefaults.GEN_PARAMS, null)) }
            .onStart { emit(Defaults(AppDefaults.GEN_PARAMS, null)) }
        val imagesFlow = combine(images?.state ?: flowOf(DraftImagesState()), engine.droppedImages) { d, dropped ->
            d to (dropped[chatId] ?: 0)
        }
        val compactionFlow = combine(
            // Une panne de lecture ne doit pas casser l'écran.
            if (chatId == null) flowOf(emptyList()) else chats.observeCompactions(chatId).catch { emit(emptyList()) }.onStart { emit(emptyList()) },
            engine.compacting.map { it[chatId] }.distinctUntilChanged(),
        ) { list, progress -> list to progress }
        combine(core, extras, threadFailed, defaults) { c, e, failed, d -> buildState(c, e, failed, d) }
            .combine(imagesFlow) { s, (draftImages, dropped) -> s.copy(draftImages = draftImages, droppedImages = dropped) }
            .combine(compactionFlow) { s, (compactions, progress) -> s.withContext(compactions, progress) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ChatUiState(chatId = chatId, isDraft = chatId == null))
    }

    private data class Core(
        val draft: ChatDraft,
        val meta: DraftMeta,
        val load: ChatLoad,
        val thread: List<ThreadItem>,
        val generating: Boolean,
    )

    private data class Defaults(
        val params: GenParams,
        val promptId: String?,
        val activeProvider: Provider = Provider.FIREWORKS,
        val providersWithKey: Set<Provider> = emptySet(),
        val modelFilter: ModelFilter = ModelFilter.ALL,
        val autoCompact: Boolean = false,
        val webSearch: Boolean = false,
        val webNoticeAccepted: Boolean = false,
    )

    private data class ModelLists(val active: List<ModelInfo>, val owner: List<ModelInfo>, val plan: PlanInfo?)

    private data class Extras(
        val models: ModelLists,
        val prompts: List<SystemPrompt>,
        val localParams: GenParams?,
        val thinking: Map<String, ThinkingMode>,
        val editing: String?,
    )

    private fun buildState(c: Core, e: Extras, threadFailed: Boolean, defaults: Defaults): ChatUiState {
        if (chatId == null) {
            val d = c.draft
            return ChatUiState(
                chatId = null,
                isDraft = true,
                loaded = c.meta.ready,
                title = "",
                modelId = d.modelId,
                modelAvailable = d.modelId == null || e.models.owner.isEmpty() || e.models.owner.any { it.id == d.modelId },
                modelInfo = e.models.owner.firstOrNull { it.id == d.modelId },
                models = e.models.active,
                activeProvider = defaults.activeProvider,
                providersWithKey = defaults.providersWithKey,
                modelFilter = defaults.modelFilter,
                plan = e.models.plan,
                prompts = e.prompts,
                selectedPromptId = d.prompt?.id,
                promptName = d.prompt?.name,
                promptText = d.prompt?.text,
                promptLocked = false,
                params = e.localParams ?: defaults.params,
                generating = false,
                canSend = c.meta.ready && d.modelId != null && !c.meta.sending,
                defaultParams = defaults.params,
                defaultPromptId = defaults.promptId,
                webSearch = defaults.webSearch,
                webNoticeAccepted = defaults.webNoticeAccepted,
            )
        }
        val chat = (c.load as? ChatLoad.Loaded)?.chat
        val failed = c.load is ChatLoad.Failed || threadFailed
        val loaded = c.load is ChatLoad.Loaded || failed
        return ChatUiState(
            chatId = chatId,
            isDraft = false,
            loaded = loaded,
            loadError = failed,
            notFound = c.load is ChatLoad.Loaded && chat == null && !failed,
            title = chat?.title.orEmpty(),
            modelId = chat?.modelId,
            modelAvailable = chat == null || e.models.owner.isEmpty() || e.models.owner.any { it.id == chat.modelId },
            modelInfo = e.models.owner.firstOrNull { it.id == chat?.modelId },
            models = e.models.active,
            activeProvider = defaults.activeProvider,
            providersWithKey = defaults.providersWithKey,
            modelFilter = defaults.modelFilter,
            plan = e.models.plan,
            prompts = e.prompts,
            promptName = chat?.systemPromptName,
            promptText = chat?.systemPromptText,
            promptLocked = true,
            params = e.localParams ?: defaults.params,
            thread = c.thread,
            generating = c.generating,
            editingMessageId = e.editing,
            thinkingOverrides = e.thinking,
            canSend = chat != null && !c.generating && !failed,
            defaultParams = defaults.params,
            defaultPromptId = defaults.promptId,
            autoCompact = defaults.autoCompact,
            webSearch = defaults.webSearch,
            webNoticeAccepted = defaults.webNoticeAccepted,
        )
    }

    private fun ChatUiState.withContext(compactions: List<Compaction>, progress: CompactionProgress?): ChatUiState {
        if (thread.isEmpty()) return copy(compacting = progress)
        val path = thread.map { it.message }
        return copy(
            usage = ContextEstimator.usage(promptText, path, countImages = vision != false, compactions = compactions),
            compaction = compactions.placedOn(path).lastOrNull(),
            compacting = progress,
        )
    }

    init {
        if (chatId == null) {
            viewModelScope.launch { initDraft() }
            viewModelScope.launch {
                // La liste de modèles peut arriver après: si aucun modèle n'est choisi, prendre le premier.
                models.models.collect { list ->
                    val first = list.firstOrNull()?.id
                    if (first != null && draft.value.modelId == null) draft.update { it.copy(modelId = first) }
                }
            }
            // Le brouillon suit le fournisseur actif: si on change de mode (depuis le sélecteur), son modèle passe
            // au modèle par défaut de ce fournisseur (sinon le premier de sa liste).
            viewModelScope.launch {
                settings.settings.catch { }.map { it.activeProvider }.distinctUntilChanged().collect { active ->
                    val current = draft.value.modelId?.let { Provider.fromModelId(it) }
                    if (current != null && current != active) {
                        val s = settings.settings.first()
                        val next = s.defaultModelIds[active]
                            ?: models.modelsFor(active).first().firstOrNull()?.id
                        draft.update { it.copy(modelId = next) }
                    }
                }
            }
        }
        viewModelScope.launch {
            // Quand les réglages reflètent les paramètres locaux, on cesse de les superposer.
            settings.settings.catch { }.collect { s ->
                if (localParams.value == s.defaultParams) localParams.value = null
            }
        }
    }

    private suspend fun initDraft() {
        try {
            val s = settings.settings.first()
            val prompt = s.defaultSystemPromptId?.let { prompts.get(it) }
            val first = models.models.first().firstOrNull()?.id
            draft.value = ChatDraft(
                modelId = s.defaultModelIds[s.activeProvider] ?: s.defaultModelId ?: first,
                prompt = prompt,
                params = s.defaultParams,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice("Impossible de charger les réglages par défaut.")
        } finally {
            draftMeta.update { it.copy(ready = true) }
        }
    }

    // ------------------------------------------------------------------ envoi

    /**
     * Envoie [text]. Brouillon: crée le chat (modèle, snapshot du prompt résolu, paramètres) puis envoie puis
     * demande la navigation. Retourne true si l'envoi est accepté.
     *
     * Chat existant: l'écran peut vider son champ tout de suite. Brouillon: la création du chat peut encore échouer
     * (le texte ne doit alors PAS être perdu) — l'écran ne vide son champ qu'à l'événement
     * [ChatUiEvent.OpenChat] (`fromDraft`), voir [clearsDraftImmediately].
     */
    fun send(text: String): Boolean {
        // Lu à la source: l'état combiné peut avoir un temps de retard sur le dernier ajout ou retrait.
        val names = images?.state?.value?.names.orEmpty()
        if (text.isBlank() && names.isEmpty()) return false
        val s = state.value
        if (images?.state?.value?.busy == true) return false
        if (names.isNotEmpty() && s.vision == false) {
            notice(ImageNotices.NO_VISION_DRAFT)
            return false
        }
        if (names.isNotEmpty() && images?.state?.value?.tooHeavy == true) {
            notice(ImageNotices.TOO_HEAVY)
            return false
        }
        if (chatId != null) {
            if (s.generating || !s.canSend) return false
            engine.send(chatId, text, names)
            images?.clear()
            eventChannel.trySend(ChatUiEvent.ScrollToBottom)
            return true
        }
        val d = draft.value
        val modelId = d.modelId
        if (modelId == null) {
            notice("Aucun modèle disponible : recharge la liste depuis la pastille du modèle.")
            return false
        }
        val meta = draftMeta.value
        if (meta.sending || !meta.ready) return false
        draftMeta.value = meta.copy(sending = true)
        scope.launch {
            try {
                // Trace seulement: la source de vérité des paramètres est le réglage global, lu à chaque requête.
                val global = localParams.value ?: settings.settings.first().defaultParams
                val id = chats.createChat(modelId, d.promptSnapshot(clock()), global)
                engine.send(id, text, names)
                images?.clear()
                eventChannel.send(ChatUiEvent.OpenChat(id, fromDraft = true))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                draftMeta.update { it.copy(sending = false) }
                notice("Impossible de créer le chat : ${e.message ?: e::class.java.simpleName}")
            }
        }
        return true
    }

    fun stop() {
        chatId?.let { engine.stop(it) }
    }

    // ------------------------------------------------------------------ question à part (/btw)

    private val asides = AsideController(engine, viewModelScope)
    val aside: StateFlow<AsideState?> get() = asides.state

    private fun asideAsk(turns: List<AsideTurn>, question: String) =
        AsideAsk(chatId, state.value.modelId.orEmpty(), if (chatId == null) draft.value.promptSnapshot(clock())?.text else null, turns, question)

    /** Ouvre la feuille; [question] vide = rien n'est encore demandé. */
    fun openAside(question: String = "") {
        if (state.value.modelId == null) {
            notice("Aucun modèle disponible : recharge la liste depuis la pastille du modèle.")
            return
        }
        flushParams()
        asides.ask(question.trim()) { turns -> asideAsk(turns, question.trim()) }
    }

    fun retryAside() = asides.retry(::asideAsk)
    fun stopAside() = asides.stop()
    fun closeAside() {
        val lost = aside.value?.entries?.lastOrNull()?.let { it.running && !it.applying && it.result.pending > 0 } == true
        asides.close()
        if (lost) notice("Demande interrompue : aucun message n'a été modifié.")
    }

    /** Modifications faites par `/btw` dans ce chat, les dernières d'abord. */
    val editBatches: StateFlow<List<EditBatch>> =
        (if (chatId == null) flowOf(emptyList()) else chats.observeEditBatches(chatId).catch { emit(emptyList()) })
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun undoEdits(editIds: List<String>, force: Boolean) {
        if (state.value.generating) {
            notice("Attends la fin de la réponse en cours pour annuler.")
            return
        }
        scope.launch {
            runCatchingNotice {
                val result = chats.undoEdits(editIds, force)
                val kept = result.conflicts.size
                if (kept > 0) notice(if (kept == 1) "1 texte a changé depuis : il n'a pas été rétabli." else "$kept textes ont changé depuis : ils n'ont pas été rétablis.")
            }
        }
    }

    // ------------------------------------------------------------------ messages

    fun regenerate(assistantMessageId: String) {
        if (chatId == null || state.value.generating) return
        engine.regenerate(assistantMessageId)
        eventChannel.trySend(ChatUiEvent.ScrollToBottom)
    }

    /**
     * « Réessayer » sur un message assistant en erreur. Le contrat ne permet de relancer qu'en créant un frère
     * (`regenerate` -> `addAssistantSibling`): sans précaution, chaque échec laisserait un bloc d'erreur de plus
     * (« 1/4 »). Choix: on crée le frère comme d'habitude, puis, quand la nouvelle génération est terminée
     * (COMPLETE ou ERROR; pas INTERRUPTED, où l'utilisateur a pu vouloir garder les deux), l'ancien message en
     * erreur — s'il n'a aucun contenu utile — est supprimé (`deleteSubtree`). Il ne reste ainsi qu'une réponse.
     */
    fun retry(failedMessageId: String) {
        val id = chatId ?: return
        if (state.value.generating) return
        val failed = state.value.thread.firstOrNull { it.message.id == failedMessageId }?.message ?: return
        engine.regenerate(failedMessageId)
        eventChannel.trySend(ChatUiEvent.ScrollToBottom)
        if (!RetryCleanup.isDroppable(failed)) return
        scope.launch {
            try {
                val finished = withTimeoutOrNull(RETRY_CLEANUP_TIMEOUT_MS) {
                    chats.observeThread(id).first { RetryCleanup.replacement(it, failedMessageId) != null }
                }?.let { RetryCleanup.replacement(it, failedMessageId) }
                if (finished != null && RetryCleanup.shouldDropFailed(finished)) chats.deleteSubtree(failedMessageId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // nettoyage facultatif: ne jamais gêner l'utilisateur
            }
        }
    }

    fun startEdit(messageId: String) {
        if (chatId == null || state.value.generating) return
        editing.value = messageId
    }

    fun cancelEdit() {
        editing.value = null
    }

    /** « Enregistrer »: modifie le texte sur place (pas de branche, pas de régénération). */
    fun saveEdit(messageId: String, newText: String, images: List<String> = emptyList()) {
        editing.value = null
        if (newText.isBlank() && images.isEmpty()) return
        scope.launch { runCatchingNotice { chats.editInPlace(messageId, newText, images) } }
    }

    /** « Envoyer » sur un message utilisateur: crée la branche et régénère. */
    fun sendEdit(messageId: String, newText: String, images: List<String> = emptyList()) {
        if ((newText.isBlank() && images.isEmpty()) || state.value.generating) return
        editing.value = null
        engine.editAndResend(messageId, newText, images)
        eventChannel.trySend(ChatUiEvent.ScrollToBottom)
    }

    fun deleteMessage(messageId: String) {
        if (state.value.generating) return
        scope.launch { runCatchingNotice { chats.deleteSubtree(messageId) } }
    }

    fun fork(messageId: String) {
        val id = chatId ?: return
        scope.launch {
            runCatchingNotice {
                val newId = chats.fork(id, messageId)
                eventChannel.send(ChatUiEvent.OpenChat(newId))
            }
        }
    }

    /** Flèches « ‹ 2/3 › »: [delta] = -1 ou +1. */
    fun selectSibling(item: ThreadItem, delta: Int) {
        if (state.value.generating) return
        val target = item.siblingIds.getOrNull(item.siblingIndex + delta) ?: return
        scope.launch { runCatchingNotice { chats.selectSibling(target) } }
    }

    /** Message ouvert dans la vue de sélection (survit à une rotation, jamais enregistré). */
    val selection = MutableStateFlow<SelectionRequest?>(null)

    // ------------------------------------------------------------------ compactage

    /** [kind] null = le modèle choisit. */
    fun compact(kind: CompactionKind?, redo: Boolean = false) {
        if (chatId == null || state.value.generating) return
        engine.compact(chatId, kind, redo)
    }

    fun editSummary(compactionId: String, summary: String) {
        if (summary.isBlank()) return
        scope.launch { runCatchingNotice { chats.editCompaction(compactionId, summary.trim()) } }
    }

    fun undoCompaction(compactionId: String) {
        if (state.value.generating) return
        scope.launch { runCatchingNotice { chats.deleteCompaction(compactionId) } }
    }

    fun setAutoCompact(enabled: Boolean) {
        scope.launch { runCatchingNotice { settings.setAutoCompact(enabled) } }
    }

    fun setWebSearch(enabled: Boolean) {
        scope.launch { runCatchingNotice { settings.setWebSearch(enabled) } }
    }

    // ------------------------------------------------------------------ thinking

    fun toggleThinking(messageId: String, current: ThinkingMode) {
        setThinking(messageId, ThinkingStates.onHamburger(current))
    }

    fun showAllThinking(messageId: String, current: ThinkingMode) {
        setThinking(messageId, ThinkingStates.onShowAll(current))
    }

    fun shrinkThinking(messageId: String, current: ThinkingMode) {
        setThinking(messageId, ThinkingStates.onShrink(current))
    }

    private fun setThinking(messageId: String, mode: ThinkingMode) {
        thinking.update { it + (messageId to mode) }
    }

    // ------------------------------------------------------------------ chat: titre, modèle, prompt, paramètres

    fun rename(title: String) {
        val id = chatId ?: return
        scope.launch { runCatchingNotice { chats.renameChat(id, title.trim()) } }
    }

    fun copyConversation() {
        val s = state.value
        val text = ConversationFormatter.format(
            title = s.title,
            modelId = s.modelId,
            promptName = s.promptName,
            messages = s.thread.map { it.message },
            live = engine.streaming.value,
        )
        eventChannel.trySend(ChatUiEvent.CopyText(text, "Conversation copiée"))
    }

    /** Mode actif (segment du sélecteur de modèle). Le brouillon suit; un chat existant garde son modèle. */
    fun setActiveProvider(provider: Provider) {
        scope.launch { runCatchingNotice { settings.setActiveProvider(provider) } }
    }

    fun setModelFilter(filter: ModelFilter) {
        scope.launch { runCatchingNotice { settings.setModelFilter(filter) } }
    }

    /** Modèle: brouillon = en mémoire; chat existant = `updateChatSettings`. Toujours modifiable. */
    fun setModel(modelId: String) {
        // Verrouillé ou hors plan: autorisé, mais on prévient (l'API renverra l'erreur détaillée).
        modelWarning(state.value.models.firstOrNull { it.id == modelId })?.let { notice(it) }
        if (chatId == null) {
            draft.update { it.copy(modelId = modelId) }
        } else {
            scope.launch { runCatchingNotice { chats.updateChatSettings(chatId, modelId = modelId) } }
        }
    }

    /** Prompt système: UNIQUEMENT pour un brouillon (verrouillé ensuite). null = aucun. */
    fun setPrompt(promptId: String?) {
        if (chatId != null) return
        val prompt = promptId?.let { id -> state.value.prompts.firstOrNull { it.id == id } }
        draft.update { it.copy(prompt = prompt) }
    }

    private var pendingParams: GenParams? = null
    private var saveJob: Job? = null

    /**
     * Paramètres de génération GLOBAUX (brouillon comme chat existant): appliqués à l'affichage tout de suite,
     * enregistrés dans les réglages après [paramsDebounceMs]. Changer de modèle n'y touche jamais.
     */
    fun setParams(params: GenParams) {
        localParams.value = params
        pendingParams = params
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(paramsDebounceMs)
            persistParams()
        }
    }

    /** Enregistre tout de suite les paramètres en attente (fermeture de la feuille, sortie d'écran). */
    fun flushParams() {
        if (pendingParams == null) return
        saveJob?.cancel()
        scope.launch { persistParams() }
    }

    private suspend fun persistParams() {
        val p = pendingParams ?: return
        pendingParams = null
        try {
            settings.setDefaultParams(p)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (localParams.value == p) localParams.value = null
            notice("Erreur : ${e.message ?: e::class.java.simpleName}")
        }
    }

    suspend fun refreshModels(): Result<Unit> {
        val provider = try {
            settings.settings.first().activeProvider
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Provider.FIREWORKS
        }
        val result = models.refresh(provider)
        if (result.isSuccess && provider == Provider.FEATHERLESS) runCatching { models.refreshPlan() }
        return result
    }

    // ------------------------------------------------------------------ utilitaires

    private companion object {
        const val RETRY_CLEANUP_TIMEOUT_MS = 30 * 60 * 1000L
    }

    private fun notice(message: String) {
        eventChannel.trySend(ChatUiEvent.Notice(message))
    }

    private suspend fun runCatchingNotice(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice("Erreur : ${e.message ?: e::class.java.simpleName}")
        }
    }
}
