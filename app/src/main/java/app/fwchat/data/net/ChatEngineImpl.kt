package app.fwchat.data.net

import app.fwchat.domain.ApiImage
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideEdits
import app.fwchat.domain.EditDesk
import app.fwchat.domain.AsideText
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.WebTrace
import app.fwchat.domain.AppDefaults
import app.fwchat.domain.Chat
import app.fwchat.domain.ChatEngine
import app.fwchat.domain.ChatRepository
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.Compaction
import app.fwchat.domain.CompactionException
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.CompactionPlanner
import app.fwchat.domain.CompactionProgress
import app.fwchat.domain.CompactionText
import app.fwchat.domain.ContextBudget
import app.fwchat.domain.ContextEstimator
import app.fwchat.domain.ContextUsage
import app.fwchat.domain.CompactionPrompts
import app.fwchat.domain.ToolCall
import app.fwchat.domain.ToolSpec
import app.fwchat.domain.WebException
import app.fwchat.domain.WebTools
import app.fwchat.domain.EngineEvent
import app.fwchat.domain.effectiveContextLength
import app.fwchat.domain.placedOn
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelRepository
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.Role
import app.fwchat.domain.SettingsRepository
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.StreamingText
import app.fwchat.domain.imageLimits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/**
 * Orchestre les générations. Une génération à la fois par chat; tout tourne dans [scope]
 * (scope applicatif), donc une génération survit à la navigation.
 *
 * @param publishIntervalMs période de publication de [streaming] (conflation).
 * @param checkpointIntervalMs période des checkpoints DB pendant le streaming.
 */
class ChatEngineImpl(
    private val chats: ChatRepository,
    private val models: ModelRepository,
    private val settings: SettingsRepository,
    private val apis: ProviderApis,
    private val scope: CoroutineScope,
    private val publishIntervalMs: Long = 40,
    private val checkpointIntervalMs: Long = 1000,
    /**
     * Suspend jusqu'à ce que l'application soit prête à générer (ex.: `recoverInterrupted()` terminé,
     * pour qu'il ne marque pas INTERRUPTED un message légitime en cours). Attendu au début de chaque génération.
     */
    private val awaitReady: suspend () -> Unit = {},
    private val planner: ImagePlanner? = null,
    /** null = pas de recherche web. */
    private val web: WebTools? = null,
    private val today: () -> LocalDate = LocalDate::now,
) : ChatEngine {

    private val _streaming = MutableStateFlow<Map<String, StreamingText>>(emptyMap())
    override val streaming: StateFlow<Map<String, StreamingText>> = _streaming.asStateFlow()

    private val _generating = MutableStateFlow<Set<String>>(emptySet())
    override val generatingChats: StateFlow<Set<String>> = _generating.asStateFlow()

    private val _asidesRunning = MutableStateFlow(0)
    override val asidesRunning: StateFlow<Int> = _asidesRunning.asStateFlow()

    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 32)
    override val events: SharedFlow<EngineEvent> = _events.asSharedFlow()

    private val _droppedImages = MutableStateFlow<Map<String, Int>>(emptyMap())
    override val droppedImages: StateFlow<Map<String, Int>> = _droppedImages.asStateFlow()

    private val _compacting = MutableStateFlow<Map<String, CompactionProgress>>(emptyMap())
    override val compacting: StateFlow<Map<String, CompactionProgress>> = _compacting.asStateFlow()

    private val lock = Any()
    private val jobs = HashMap<String, Job>()

    // ------------------------------------------------------------------ API publique

    override fun send(chatId: String, text: String, images: List<String>) {
        if (text.isBlank() && images.isEmpty()) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            setup(chatId) {
                val chat = chats.getChat(chatId) ?: return@setup
                val path = chats.getActivePath(chatId)
                generate(chat) {
                    val user = chats.addUserMessage(chatId, path.lastOrNull()?.id, text, images)
                    (path + user) to chats.addAssistantPlaceholder(chatId, user.id, chat.modelId)
                }
            }
        }
        if (!claim(chatId, job)) {
            job.cancel()
            _events.tryEmit(EngineEvent.Error(BUSY_MESSAGE, chatId))
            return
        }
        job.start()
    }

    override fun editAndResend(userMessageId: String, newText: String, images: List<String>?) {
        scope.launch {
            setup(null) { ctx ->
                val old = chats.getMessage(userMessageId) ?: return@setup
                if (newText.isBlank() && (images ?: old.images).isEmpty()) return@setup
                ctx.chatId = old.chatId
                if (!claimCurrent(old.chatId)) return@setup
                val chat = chats.getChat(old.chatId) ?: return@setup
                generate(chat) {
                    val created = chats.editUserAsBranch(userMessageId, newText, images)
                    val history = pathUpTo(old.chatId, created)
                    history to chats.addAssistantPlaceholder(old.chatId, created.id, chat.modelId)
                }
            }
        }
    }

    override fun regenerate(assistantMessageId: String) {
        scope.launch {
            setup(null) { ctx ->
                val old = chats.getMessage(assistantMessageId) ?: return@setup
                ctx.chatId = old.chatId
                val parentId = old.parentId ?: return@setup
                if (!claimCurrent(old.chatId)) return@setup
                val chat = chats.getChat(old.chatId) ?: return@setup
                val parent = chats.getMessage(parentId) ?: return@setup
                val history = pathUpTo(old.chatId, parent)
                generate(chat) { history to chats.addAssistantSibling(assistantMessageId, chat.modelId) }
            }
        }
    }

    override fun compact(chatId: String, kind: CompactionKind?, redo: Boolean) {
        scope.launch {
            setup(chatId) {
                if (!claimCurrent(chatId)) return@setup
                val chat = chats.getChat(chatId) ?: return@setup
                try {
                    val path = chats.getActivePath(chatId)
                    if (compact(chat, path, contextLimit(chat.modelId), kind, redo) == null) {
                        _events.tryEmit(EngineEvent.Error(NOTHING_TO_COMPACT, chatId))
                    }
                } catch (e: CompactionException) {
                    _events.tryEmit(EngineEvent.Error(e.message.orEmpty(), chatId))
                }
            }
        }
    }

    override fun aside(ask: AsideAsk): Flow<AsideUpdate> = channelFlow {
        val buffer = Buffer()
        val outcome = Outcome()
        var session: WebSession? = null
        var requests: AsideRequests? = null
        var edits: EditSession? = null
        fun pending() = edits?.desk?.changed.orEmpty().count { it != EditDesk.SUMMARY }
        fun update(error: String? = null, applied: AsideEdits? = null) = AsideUpdate(
            buffer.snapshot(), session?.trace, requests?.omitted == true, outcome.finishReason == "length", error, applied,
            if (applied == null) pending() else 0,
        )
        var applied: AsideEdits? = null
        val error = try {
            awaitReady()
            val chat = if (ask.chatId == null) {
                Chat("", "", ask.modelId, null, ask.systemPrompt, AppDefaults.GEN_PARAMS, null, 0, 0)
            } else {
                chats.getChat(ask.chatId) ?: throw CompactionException("Cette conversation n'existe plus.")
            }
            val provider = Provider.fromModelId(chat.modelId)
            val path = ask.chatId?.let { chats.getActivePath(it) }.orEmpty()
            // La réponse en cours dans le chat est montrée à part: jamais comme un tour de l'assistant inachevé.
            val writing = path.lastOrNull()?.takeIf { it.status == MessageStatus.STREAMING }
            val history = if (writing == null) path else path.dropLast(1)
            val partial = writing?.let { _streaming.value[it.id]?.content ?: it.content }.orEmpty()
            val raw = ask.turns.filter { it.answer.isNotBlank() }.flatMap { listOf(asideMessage(Role.USER, it.question), asideMessage(Role.ASSISTANT, it.answer, it.web)) } +
                asideMessage(Role.USER, ask.question)
            fun turns(editable: Int) = raw.mapIndexed { i, m ->
                val last = i == raw.lastIndex
                if (m.role == Role.USER) m.copy(content = AsideText.wrap(m.content, if (last) partial else "", if (last) editable else 0)) else m
            }
            if (ask.chatId != null && history.any { it.content.isNotBlank() }) {
                val summary = chats.getCompactions(ask.chatId).placedOn(history).lastOrNull()?.compaction
                edits = EditSession(EditDesk(history, summary), AsideText.mayAskChange(ask.question, followUp = ask.turns.isNotEmpty()))
            }
            val built = AsideRequests(chat, history, ::turns, if (toolsWork(chat)) history.size.takeIf { edits != null } ?: 0 else 0, provider)
            requests = built
            session = webSession(history + raw)
            val key = settings.apiKey(provider)?.takeIf { it.isNotBlank() } ?: throw FireworksException.Unauthorized("Clé API manquante")
            coroutineScope {
                val ticker = launch {
                    while (true) {
                        delay(publishIntervalMs)
                        if (buffer.takeIfDirty() != null) send(update())
                    }
                }
                try {
                    converse(key, chat, history + raw, provider, built, session, buffer, outcome, edits)
                    applied = edits?.let { apply(ask, it, outcome, buffer) }
                } finally {
                    ticker.cancel()
                }
            }
            if (applied != null) null else emptyAnswer(buffer.snapshot(), outcome.finishReason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is FireworksException.ModelNotFound) refreshModelsInBackground(Provider.fromModelId(ask.modelId))
            failureText(e) + if (edits?.desk?.changed.isNullOrEmpty()) "" else " Aucun message n'a été modifié."
        }
        buffer.showStatus(null)
        send(update(error, applied))
    }.conflate().onStart { _asidesRunning.update { it + 1 } }.onCompletion { _asidesRunning.update { it - 1 } }

    /**
     * Enregistre les modifications préparées, en une fois. Attend que le chat soit libre: une réponse ou un compactage en
     * cours a été demandé avec les anciens textes, et rien ne doit s'écrire en même temps. null = rien à enregistrer.
     */
    private suspend fun apply(ask: AsideAsk, edits: EditSession, outcome: Outcome, buffer: Buffer): AsideEdits? {
        val chatId = ask.chatId ?: return null
        val plan = edits.desk.plan()
        if (plan.isEmpty()) return null
        val writing = Job()
        try {
            while (!claim(chatId, writing)) {
                buffer.showStatus("Modifications prêtes, en attente de la fin de la réponse en cours…")
                _generating.first { chatId !in it }
            }
            return withContext(NonCancellable) {
                if (!ask.mayApply()) return@withContext null
                val partial = edits.partial || outcome.finishReason == "length"
                val result = chats.applyEdits(chatId, ask.question, partial, plan)
                AsideEdits(
                    result.batch?.id, result.batch?.messages ?: 0, result.batch?.edits.orEmpty().any { it.summary }, result.skipped, partial,
                )
            }
        } finally {
            writing.complete()
        }
    }

    private suspend fun toolsWork(chat: Chat): Boolean = modelInfo(chat.modelId)?.supportsTools != false && chat.modelId !in withoutTools

    private fun asideMessage(role: Role, text: String, web: WebTrace? = null) = Message(
        "", "", null, role, text, null, null, 0, 0, null, MessageStatus.COMPLETE, null, null, false, null, null, null, web = web,
    )

    override fun stop(chatId: String) {
        val job = synchronized(lock) { jobs[chatId] }
        job?.cancel()
    }

    // ------------------------------------------------------------------ une génération par chat

    private fun claim(chatId: String, job: Job): Boolean {
        synchronized(lock) {
            if (jobs.containsKey(chatId)) return false
            jobs[chatId] = job
            _generating.update { it + chatId }
        }
        job.invokeOnCompletion { release(chatId, job) }
        return true
    }

    private fun release(chatId: String, job: Job) {
        synchronized(lock) {
            if (jobs[chatId] === job) {
                jobs.remove(chatId)
                _generating.update { it - chatId }
            }
        }
    }

    /** Pour editAndResend/regenerate: le chat n'est connu qu'une fois le message lu. */
    private suspend fun claimCurrent(chatId: String): Boolean {
        val ok = claim(chatId, currentCoroutineContext().job)
        if (!ok) _events.tryEmit(EngineEvent.Error(BUSY_MESSAGE, chatId))
        return ok
    }

    /** Chat concerné par une préparation, renseigné dès qu'il est connu (pour étiqueter les erreurs). */
    private class SetupContext(var chatId: String?)

    /**
     * Attend que l'app soit prête puis exécute la préparation; une erreur d'accès DB est remontée en événement
     * (étiqueté par chat quand il est connu). L'annulation est propagée.
     */
    private suspend fun setup(chatId: String?, block: suspend (SetupContext) -> Unit) {
        val ctx = SetupContext(chatId)
        try {
            awaitReady()
            block(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _events.tryEmit(EngineEvent.Error("Erreur interne: ${e.message ?: e::class.java.simpleName}", ctx.chatId))
        }
    }

    /**
     * Crée les messages (utilisateur éventuel + placeholder STREAMING) sous [NonCancellable], puis lance [stream].
     * Un Stop qui arrive pendant la création ne laisse donc jamais un message STREAMING sans finalisation:
     * si l'annulation survient entre le commit et le retour, [stream] finalise le placeholder en INTERRUPTED.
     */
    private suspend fun generate(chat: Chat, create: suspend () -> Pair<List<Message>, Message>) {
        var created: Pair<List<Message>, Message>? = null
        try {
            withContext(NonCancellable) { created = create() }
        } catch (e: CancellationException) {
            if (created == null) throw e
        }
        val (history, placeholder) = created ?: return
        if (stream(chat, history, placeholder)) compactIfNearlyFull(chat)
    }

    /** Chemin actif racine -> [target] inclus (repli sur la remontée des parents si [target] n'est pas sur le chemin actif). */
    private suspend fun pathUpTo(chatId: String, target: Message): List<Message> {
        val active = chats.getActivePath(chatId)
        val idx = active.indexOfFirst { it.id == target.id }
        if (idx >= 0) return active.subList(0, idx + 1)
        val out = ArrayDeque<Message>()
        var cur: Message? = target
        while (cur != null) {
            out.addFirst(cur)
            cur = cur.parentId?.let { chats.getMessage(it) }
        }
        return out.toList()
    }

    // ------------------------------------------------------------------ requête

    /** Paramètres GLOBAUX (Réglages) passés par l'appelant; `chat.params` n'est plus la source de vérité. */
    internal fun buildRequest(
        chat: Chat, history: List<Message>, globalParams: GenParams, images: HistoryImages = HistoryImages(),
        /** Résumé de ce qui précède [history], placé au début de son premier message utilisateur. */
        compaction: Compaction? = null,
    ): ChatRequest {
        val messages = ArrayList<ApiMessage>()
        chat.systemPromptText?.takeIf { it.isNotBlank() }?.let { messages += ApiMessage("system", it) }
        history.forEach { m ->
            if (m.images.isNotEmpty()) {
                messages += images.message(m)
            } else if (m.content.isNotEmpty()) {
                messages += ApiMessage(if (m.role == Role.USER) "user" else "assistant", m.content)
            }
        }
        if (compaction != null) {
            val first = messages.indexOfFirst { it.role == "user" }
            if (first >= 0) messages[first] = messages[first].let { it.copy(content = CompactionText.block(compaction) + it.content) }
        }
        // La coercition (reasoning « none » refusé par GLM / gpt-oss) ne vaut que pour Fireworks; Featherless traduit
        // le raisonnement en chat_template_kwargs dans son client et n'envoie jamais reasoning_effort.
        val params = if (Provider.fromModelId(chat.modelId) == Provider.FIREWORKS) {
            GenParamsCompat.forModel(globalParams, chat.modelId)
        } else {
            globalParams
        }
        return ChatRequest(model = chat.modelId, messages = messages, params = params)
    }

    /** Images de l'historique prêtes à partir. [vision] false = le modèle ne les lit pas, rien n'est joint. */
    internal class HistoryImages(
        private val vision: Boolean = true,
        /** Message -> fichiers à envoyer, dans l'ordre (null = absent ou retiré). */
        private val files: Map<String, List<File?>> = emptyMap(),
        /** Nombre d'images retirées par message, faute de place. */
        private val dropped: Map<String, Int> = emptyMap(),
    ) {
        /** Une image qui ne part pas laisse une mention: l'IA sait qu'il en manque, et le tour n'est jamais vide. */
        fun message(m: Message): ApiMessage {
            val sent = files[m.id].orEmpty().filterNotNull()
            val tooHeavy = dropped[m.id] ?: 0
            val missing = m.images.size - sent.size - tooHeavy
            val notes = buildList {
                if (tooHeavy > 0) add("[$tooHeavy image(s) jointe(s) ici, non renvoyée(s) : requête trop lourde]")
                if (missing > 0) {
                    val why = if (vision) "plus disponible(s)" else "non transmise(s) : ce modèle ne lit pas les images"
                    add("[$missing image(s) jointe(s) ici, $why]")
                }
            }
            val text = (listOf(m.content) + notes).filter { it.isNotBlank() }.joinToString("\n\n")
            return ApiMessage("user", text, sent.map(::ApiImage))
        }
    }

    /**
     * Prépare les images de [history] dans les limites du service: allégées si besoin, puis les plus anciennes retirées.
     * Celles du dernier message utilisateur ne le sont jamais: s'il ne tient pas à lui seul, la requête ne part pas.
     */
    private suspend fun prepareImages(chat: Chat, history: List<Message>, aside: Boolean = false): HistoryImages {
        val withImages = history.filter { it.images.isNotEmpty() }
        // Liste de modèles non chargée = on envoie: le serveur tranchera, jamais d'oubli silencieux.
        val vision = withImages.isEmpty() || modelInfo(chat.modelId)?.supportsImageInput != false
        if (withImages.isEmpty() || !vision || planner == null) {
            if (!aside) _droppedImages.update { it - chat.id }
            return HistoryImages(vision)
        }
        val plan = planner.plan(withImages.flatMap { it.images }, Provider.fromModelId(chat.modelId).imageLimits)
        val files = HashMap<String, List<File?>>()
        val dropped = HashMap<String, Int>()
        var from = 0
        for (m in withImages) {
            files[m.id] = plan.files.subList(from, from + m.images.size)
            (plan.dropped - from).coerceIn(0, m.images.size).let { if (it > 0) dropped[m.id] = it }
            from += m.images.size
        }
        if (aside) return HistoryImages(files = files, dropped = dropped)
        val current = history.lastOrNull { it.role == Role.USER }
        if (current != null && current.id in dropped) throw FireworksException.RequestTooLarge("Images trop lourdes")
        _droppedImages.update { if (plan.dropped > 0) it + (chat.id to plan.dropped) else it - chat.id }
        return HistoryImages(files = files, dropped = dropped)
    }

    private suspend fun modelInfo(modelId: String): ModelInfo? = try {
        models.modelsFor(Provider.fromModelId(modelId)).first().firstOrNull { it.id == modelId }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** NanoGPT: seul un niveau de raisonnement accepté par le modèle est envoyé (les autres donnent une erreur 400). */
    private suspend fun adaptReasoning(request: ChatRequest, provider: Provider): ChatRequest {
        val wanted = request.params.reasoningEffort
        if (provider != Provider.NANOGPT || wanted == null) return request
        val supported = modelInfo(request.model)?.reasoningEfforts
        return request.copy(reasoningEffort = ReasoningEffortMapping.resolve(wanted, supported))
    }

    // ------------------------------------------------------------------ contexte et compactage

    /** Tokens acceptés par le modèle (lus + écrits), bornés par le plan Featherless. 0 = inconnu. */
    private suspend fun contextLimit(modelId: String): Int {
        val info = modelInfo(modelId) ?: return 0
        if (info.provider != Provider.FEATHERLESS) return info.contextLength
        return info.effectiveContextLength(models.plan.first())
    }

    private suspend fun usageOf(chat: Chat, path: List<Message>): ContextUsage = ContextEstimator.usage(
        chat.systemPromptText, path, countImages = modelInfo(chat.modelId)?.supportsImageInput != false,
        compactions = chats.getCompactions(chat.id),
    )

    /**
     * Résume le début de [path] et enregistre le résumé; null = rien de nouveau à résumer. Lève [CompactionException]
     * en cas d'échec, sans rien changer. [context] 0 = inconnu; [force] = garder moins de deux échanges s'il le faut.
     */
    private suspend fun compact(
        chat: Chat, path: List<Message>, context: Int, kind: CompactionKind? = null, redo: Boolean = false, force: Boolean = false,
    ): Compaction? {
        val placed = chats.getCompactions(chat.id).placedOn(path)
        val current = placed.lastOrNull()
        val usage = usageOf(chat, path)
        val info = modelInfo(chat.modelId)
        val vision = info?.supportsImageInput != false
        val maxTokens = globalParams().maxTokens
        val system = ContextEstimator.tokens(chat.systemPromptText.orEmpty().length, usage.charsPerToken)
        val covered = if (redo) -1 else current?.anchorIndex ?: -1
        val planned = CompactionPlanner.plan(path, covered, force) { cut ->
            val kept = path.drop(cut).sumOf { ContextEstimator.cost(it, usage.charsPerToken, vision) }
            val summary = CompactionPlanner.summaryTokens(context, Int.MAX_VALUE)
            context <= 0 || !ContextBudget.overflows(system + summary + kept, context, maxTokens)
        }
        // Refaire couvre au moins ce que couvrait l'ancien résumé.
        val cut = if (redo && current != null) maxOf(planned ?: 0, current.anchorIndex + 1) else planned ?: return null
        val base = placed.lastOrNull { !it.stale && it.anchorIndex < cut - 1 && !(redo && it === current) }
        val source = path.subList((base?.anchorIndex ?: -1) + 1, cut)

        val provider = Provider.fromModelId(chat.modelId)
        _compacting.update { it + (chat.id to CompactionProgress(0, 1)) }
        try {
            val key = settings.apiKey(provider)?.takeIf { it.isNotBlank() } ?: throw FireworksException.Unauthorized("Clé API manquante")
            val compactor = ConversationCompactor(
                chat.modelId, info, chat.systemPromptText, context, usage.charsPerToken, planner,
            ) { apis[provider].streamChat(key, it) }
            val wanted = kind ?: base?.compaction?.kind?.takeIf { !redo }
            val (type, summary) = compactor.summarize(source, base?.compaction, path.take(base?.let { it.anchorIndex + 1 } ?: 0).takeLast(2), wanted) { p ->
                _compacting.update { it + (chat.id to p) }
            }
            // Un résumé fusionné a déjà fait gagner la place du début: seul le premier peut être inutile.
            if (base == null && summary.length >= source.sumOf { it.content.length } && source.none { it.images.isNotEmpty() }) {
                throw CompactionException("Ce début de conversation est trop court pour gagner de la place en le résumant.")
            }
            return withContext(NonCancellable) {
                val saved = chats.saveCompaction(path[cut - 1].id, type, summary, chat.modelId)
                if (redo && current != null && current.compaction.anchorMessageId != saved.anchorMessageId) {
                    chats.deleteCompaction(current.compaction.id)
                }
                saved
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CompactionException) {
            throw e
        } catch (e: FireworksException) {
            throw CompactionException("Compactage impossible. ${e.toUserMessage()}", e)
        } catch (e: Exception) {
            throw CompactionException("Compactage impossible : ${e.message ?: e::class.java.simpleName}", e)
        } finally {
            _compacting.update { it - chat.id }
        }
    }

    /** Compactage automatique (facultatif) après une réponse. Un échec ne gêne pas: la conversation continue telle quelle. */
    private suspend fun compactIfNearlyFull(chat: Chat) {
        try {
            if (!settings.settings.first().autoCompact) return
            val context = contextLimit(chat.modelId)
            val path = chats.getActivePath(chat.id)
            if (context <= 0 || usageOf(chat, path).next < context * CompactionPlanner.AUTO_THRESHOLD) return
            compact(chat, path, context)
        } catch (e: CompactionException) {
            _events.tryEmit(EngineEvent.Error(e.message.orEmpty(), chat.id))
        }
    }

    private suspend fun globalParams(): GenParams = try {
        settings.settings.first().defaultParams
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppDefaults.GEN_PARAMS
    }

    /** Requêtes d'une réponse: la première, puis celles qui suivent un refus ou un appel d'outil. */
    private abstract inner class Requests(protected val chat: Chat, protected val provider: Provider) {
        protected var context = 0
        protected var prompt = 0
        protected var charsPerToken = ContextEstimator.DEFAULT_CHARS_PER_TOKEN
        protected var maxTokens: Int? = null

        abstract suspend fun first(): ChatRequest

        /** Après un refus « contexte dépassé »: nouvelle requête, ou null s'il n'y a plus rien à tenter. */
        abstract suspend fun afterOverflow(e: FireworksException.ContextLengthExceeded): ChatRequest?

        /** Même requête sans parler d'outils au modèle (il les refuse). */
        open suspend fun withoutTools(base: ChatRequest): ChatRequest = base

        /** Laisse au moins la moitié du contexte aux résultats d'outils. */
        open suspend fun lighten(base: ChatRequest): ChatRequest = base

        /** Plus rien à tenter: dit pourquoi. */
        open suspend fun explain(e: FireworksException): Throwable = e

        protected suspend fun fit(request: ChatRequest): ChatRequest = adaptReasoning(
            request.copy(params = request.params.copy(maxTokens = ContextBudget.clampOutput(prompt, context, maxTokens))), provider,
        )

        /**
         * Ajoute [extra] (appels d'outils et résultats) à la fin de [base], sans dépasser la place restante.
         * [added] = caractères déjà ajoutés à [base] depuis sa construction.
         */
        fun extend(base: ChatRequest, extra: List<ApiMessage>, added: Int, tools: List<ToolSpec>): ChatRequest {
            if (extra.isEmpty() && added == 0 && tools.isEmpty()) return base
            val used = prompt + ContextEstimator.tokens(added + extra.sumOf(::chars) + tools.sumOf { it.description.length + it.parameters.length }, charsPerToken)
            return base.copy(
                messages = base.messages + extra, tools = tools,
                params = base.params.copy(maxTokens = ContextBudget.clampOutput(used, context, maxTokens)),
            )
        }

        private fun chars(m: ApiMessage) = m.content.length + m.reasoning.orEmpty().length + m.toolCalls.sumOf { it.arguments.length + 40 }

        /** Caractères disponibles pour un résultat d'outil: la moitié de la place restante, partagée entre [calls] appels. */
        fun roomForResults(extra: List<ApiMessage>, calls: Int): Int {
            if (context <= 0) return Int.MAX_VALUE
            val left = context - prompt - ContextEstimator.tokens(extra.sumOf(::chars), charsPerToken) - ContextBudget.reserve(context, maxTokens)
            return (left / 2 * charsPerToken / calls.coerceAtLeast(1)).toInt().coerceAtLeast(0)
        }
    }

    /** Conversation principale: elle est compactée si elle ne tient plus. */
    private inner class ChatRequests(chat: Chat, private val history: List<Message>, provider: Provider) : Requests(chat, provider) {
        private var compacted = false
        private var clamped = false

        override suspend fun first(): ChatRequest {
            context = contextLimit(chat.modelId)
            if (ContextBudget.overflows(usageOf(chat, history).next, context, globalParams().maxTokens)) {
                compacted = true
                try {
                    compact(chat, history, context, force = true)
                } catch (e: CompactionException) {
                    // Ce n'était qu'une estimation: s'il reste un peu de place pour répondre, le serveur tranchera.
                    if (usageOf(chat, history).next + context / 16 > context) throw e
                }
            }
            return build()
        }

        override suspend fun afterOverflow(e: FireworksException.ContextLengthExceeded): ChatRequest? {
            val prompt = usageOf(chat, history).next
            val announced = ContextBudget.limitIn(e.message)
            context = listOfNotNull(announced, context.takeIf { it > 0 }).minOrNull() ?: 0
            val maxTokens = globalParams().maxTokens
            if (announced != null && !clamped && !ContextBudget.overflows(prompt, context, maxTokens)) {
                // Seule la place demandée pour la réponse dépassait.
                clamped = true
                return build()
            }
            if (compacted) return null
            compacted = true
            // Limite inconnue ou estimation trop basse: le serveur fait foi, la conversation doit rétrécir.
            if (context <= 0 || prompt < context) context = maxOf(1024, minOf(prompt, context.takeIf { it > 0 } ?: prompt))
            compact(chat, history, context, force = true) ?: return null
            return build()
        }

        private suspend fun build(): ChatRequest {
            val current = chats.getCompactions(chat.id).placedOn(history).lastOrNull()
            val sent = history.drop((current?.anchorIndex ?: -1) + 1)
            val params = globalParams()
            val request = buildRequest(chat, sent, params, prepareImages(chat, sent), current?.compaction)
            val usage = usageOf(chat, history)
            prompt = usage.next
            charsPerToken = usage.charsPerToken
            maxTokens = params.maxTokens
            return fit(request)
        }

        /** Le compactage ne peut plus aider: dit pourquoi. */
        override suspend fun explain(e: FireworksException): Throwable {
            val alone = history.lastOrNull { it.role == Role.USER } ?: return e
            val info = modelInfo(chat.modelId)
            val usage = usageOf(chat, history)
            val cost = ContextEstimator.cost(alone, usage.charsPerToken, info?.supportsImageInput != false)
            if (cost * 2 < usage.next) return e
            return CompactionException(
                "Ton message est trop long à lui seul pour ce modèle (environ $cost tokens" +
                    (if (context > 0) " pour un contexte de $context" else "") +
                    "). Raccourcis-le, envoie-le en plusieurs fois ou choisis un modèle à plus grand contexte.",
            )
        }
    }

    /**
     * Question à part: même contexte que le chat, suivi de [turns]. S'il ne tient pas, le début de la conversation est
     * laissé de côté pour cette requête seulement; le chat n'est ni compacté ni modifié.
     */
    private inner class AsideRequests(
        chat: Chat, private val history: List<Message>, private val turnsFor: (editable: Int) -> List<Message>,
        /** Nombre de messages modifiables avec les outils. */
        private var editable: Int, provider: Provider,
    ) : Requests(chat, provider) {
        var omitted = false
            private set
        /** Le début, retiré pour faire de la place, reste lisible avec les outils. */
        private var light = false
        private var from = 0
        private var ceiling = Int.MAX_VALUE
        private var retries = 0

        override suspend fun first(): ChatRequest {
            context = contextLimit(chat.modelId)
            return build()
        }

        override suspend fun afterOverflow(e: FireworksException.ContextLengthExceeded): ChatRequest? {
            if (from >= history.size || retries++ >= 3) return null
            ContextBudget.limitIn(e.message)?.let { context = if (context > 0) minOf(context, it) else it }
            ceiling = prompt / 2 // l'estimation était trop basse
            return build()
        }

        override suspend fun withoutTools(base: ChatRequest): ChatRequest {
            if (editable == 0) return base
            editable = 0
            return build()
        }

        override suspend fun lighten(base: ChatRequest): ChatRequest {
            if (light || context <= 0 || prompt < context / 2) return base
            light = true
            ceiling = context / 3
            return build()
        }

        private suspend fun build(): ChatRequest {
            val current = chats.getCompactions(chat.id).placedOn(history).lastOrNull()
            val start = (current?.anchorIndex ?: -1) + 1
            val params = globalParams()
            val usage = usageOf(chat, history)
            val vision = modelInfo(chat.modelId)?.supportsImageInput != false
            val turns = turnsFor(editable)
            fun cost(m: Message) = ContextEstimator.cost(m, usage.charsPerToken, vision)
            charsPerToken = usage.charsPerToken
            maxTokens = params.maxTokens
            from = maxOf(from, start)
            prompt = usage.next + turns.sumOf(::cost) - history.subList(start, from).sumOf(::cost)
            var dropped = from > start
            fun drop() {
                prompt -= cost(history[from++])
                dropped = true
                if (!light) omitted = true
            }
            while (from < history.size && (prompt > ceiling || ContextBudget.overflows(prompt, context, maxTokens))) drop()
            while (dropped && from < history.size && history[from].role != Role.USER) drop()
            val kept = history.drop(from)
            val request = buildRequest(chat, kept + turns, params, prepareImages(chat, kept, aside = true), current?.compaction)
            // Dernier tour sans réponse (en cours, ou en échec): la question le complète, pour garder l'alternance des rôles.
            val messages = request.messages.toMutableList()
            val at = messages.size - turns.size
            if (messages.getOrNull(at - 1)?.role == "user") {
                val aside = messages.removeAt(at)
                messages[at - 1] = messages[at - 1].let { it.copy(content = it.content + "\n\n" + aside.content) }
            }
            return fit(request.copy(messages = messages))
        }
    }

    // ------------------------------------------------------------------ web

    /** Modèles qui ont refusé les outils pendant cette session: on ne leur en propose plus. */
    private val withoutTools: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private suspend fun webSession(history: List<Message>): WebSession? {
        val tools = web ?: return null
        val on = try {
            settings.settings.first().webSearch
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        return if (on) WebSession(tools, history, today()) else null
    }

    /**
     * Modèle sans outils: il choisit une requête dans un appel à part, et les résultats seront joints au message de
     * l'utilisateur. null = aucune recherche utile (ou choix impossible: la réponse se fera sans).
     */
    private suspend fun searchWithoutTools(
        key: String, chat: Chat, history: List<Message>, session: WebSession, room: Int, onStatus: (String) -> Unit,
    ): String? {
        val recent = history.filter { it.content.isNotBlank() }.takeLast(5)
            .joinToString("") { CompactionPrompts.message(it.role, it.content.takeLast(2000)) }
        val ask = "Voici la fin d'une conversation :\n<conversation>\n$recent</conversation>\n\n" +
            "Nous sommes le ${today()}. Faut-il chercher sur le web pour répondre au dernier message ? Si oui, écris uniquement les " +
            "mots-clés de la meilleure recherche, sans information personnelle. Sinon (bavardage, écriture, fiction), écris uniquement NON."
        val text = StringBuilder()
        onStatus("Recherche…")
        try {
            val request = auxiliaryRequest(
                chat.modelId, modelInfo(chat.modelId), listOf(ApiMessage("user", ask)), GenParams(temperature = 0.2, maxTokens = 2000),
            )
            apis[Provider.fromModelId(chat.modelId)].streamChat(key, request).collect { if (it is StreamEvent.ContentDelta) text.append(it.text) }
        } catch (e: FireworksException) {
            return null
        }
        val query = text.toString().replace(CompactionText.THINK, "").trim().lines().lastOrNull { it.isNotBlank() }
            ?.trim()?.trim('"', '«', '»', '`', '*', ' ', '.')?.takeIf { it.isNotEmpty() && it.uppercase() !in setOf("NON", "NO") } ?: return null
        return try {
            session.search(query, room, onStatus) + "\nCite les sources utilisées en liens markdown [titre](adresse)."
        } catch (e: WebException) {
            "[La recherche web « $query » a échoué : ${e.message} Dis-le à l'utilisateur si cette information manque.]"
        }
    }

    private fun ChatRequest.withWebResults(text: String): ChatRequest {
        val last = messages.indexOfLast { it.role == "user" }
        return copy(messages = messages.mapIndexed { i, m -> if (i == last) m.copy(content = m.content + "\n\n" + text) else m })
    }

    private fun FireworksException.refusesTools(): Boolean =
        (this is FireworksException.Http && code in setOf(400, 404, 422, 501)) ||
            message.orEmpty().lowercase().let { "tool" in it || "function call" in it }

    // ------------------------------------------------------------------ streaming

    private class Buffer {
        private val content = StringBuilder()
        private val reasoning = StringBuilder()
        private var status: String? = null
        private var stepText: String? = null
        private var version = 0L
        private var contentBreak = false
        private var reasoningBreak = false
        private var published = -1L

        @Synchronized
        fun appendContent(s: String) {
            if (contentBreak && content.isNotEmpty()) content.append("\n\n")
            contentBreak = false
            content.append(s)
            version++
        }

        @Synchronized
        fun appendReasoning(s: String) {
            if (reasoningBreak && reasoning.isNotEmpty()) reasoning.append("\n\n")
            reasoningBreak = false
            reasoning.append(s)
            version++
        }

        /** La suite vient d'un autre appel au modèle: nouveau paragraphe. */
        @Synchronized
        fun nextRound() { contentBreak = true; reasoningBreak = true }

        /** Ce qui précède n'était que le commentaire d'une étape: la suite le remplace, sauf si elle est vide. */
        @Synchronized
        fun restart() {
            if (content.isNotBlank()) stepText = content.toString()
            content.clear()
            nextRound()
            version++
        }

        @Synchronized
        fun keepLastText() {
            val last = stepText ?: return
            if (content.isBlank()) { content.clear(); content.append(last); version++ }
        }

        @Synchronized
        fun showStatus(s: String?) { if (status != s) { status = s; version++ } }

        @Synchronized
        fun isEmpty() = content.isEmpty() && reasoning.isEmpty()

        @Synchronized
        fun snapshot(): StreamingText = StreamingText(content.toString(), reasoning.toString(), status)

        /** Retourne un snapshot s'il y a du nouveau depuis le dernier appel. */
        @Synchronized
        fun takeIfDirty(): StreamingText? {
            if (version == published) return null
            published = version
            return snapshot()
        }
    }

    private class Outcome {
        var usage: StreamEvent.Usage? = null
        var finishReason: String? = null
    }

    /** Fait répondre le modèle dans [buffer], avec autant d'appels qu'il en faut (outils, contexte dépassé). */
    private suspend fun converse(
        key: String, chat: Chat, history: List<Message>, provider: Provider, requests: Requests, web: WebSession?, buffer: Buffer, outcome: Outcome,
        edits: EditSession? = null,
    ) {
        var base = requests.first()
        var useTools = (web != null || edits != null) && toolsWork(chat)
        // Modèle sans outils: résultats joints au dernier message, dans la requête seulement.
        var found: String? = null
        suspend fun searchFirst() {
            found = searchWithoutTools(key, chat, history, web!!, requests.roomForResults(emptyList(), 1), buffer::showStatus)
            buffer.showStatus(null)
        }
        /** @return true si la demande était un changement, traité en entier. */
        suspend fun goWithoutTools(): Boolean {
            if (edits != null && editWithoutTools(key, chat, history, edits, outcome, buffer)) return true
            if (web != null) searchFirst()
            return false
        }
        if (!useTools && goWithoutTools()) return

        val extra = ArrayList<ApiMessage>()
        var round = 0
        var webRounds = 0
        var trimmed = false
        var withReasoning = false
        // Compte rendu des modifications déjà écrit: les étapes de relecture qui suivent ne s'affichent plus.
        var reported = false
        while (true) {
            val offerWeb = web != null && useTools && webRounds < WebSession.MAX_ROUNDS && !web.exhausted
            val offerEdits = edits != null && useTools && !edits.exhausted
            val offer = offerWeb || offerEdits
            val tools = (if (offerWeb) web!!.specs else emptyList()) + (if (offerEdits) edits!!.specs else emptyList())
            val asked = found?.let { base.withWebResults(it) } ?: base
            val request = requests.extend(asked, if (withReasoning) extra else extra.map { it.copy(reasoning = null) }, found.orEmpty().length, tools)
                .let { r ->
                    if (!offerEdits || !edits!!.asksChange) r
                    else r.copy(params = r.params.copy(temperature = minOf(r.params.temperature ?: 1.0, EditSession.TEMPERATURE)))
                }
            val content = StringBuilder()
            val reasoning = StringBuilder()
            var calls = emptyList<ToolCall>()
            try {
                apis[provider].streamChat(key, request).collect { ev ->
                    when (ev) {
                        is StreamEvent.ReasoningDelta -> {
                            if (!reported) buffer.showStatus(null)
                            reasoning.append(ev.text)
                            buffer.appendReasoning(ev.text)
                        }
                        is StreamEvent.ContentDelta -> {
                            content.append(ev.text)
                            if (!reported) {
                                buffer.showStatus(null)
                                buffer.appendContent(ev.text)
                            }
                        }
                        is StreamEvent.ToolCalls -> calls = ev.calls
                        is StreamEvent.Usage -> outcome.usage = ev
                        is StreamEvent.Finish -> outcome.finishReason = ev.reason
                    }
                }
            } catch (e: FireworksException) {
                if (content.isNotEmpty() || reasoning.isNotEmpty()) throw e
                when {
                    e is FireworksException.ContextLengthExceeded && extra.isNotEmpty() && !trimmed -> {
                        trimmed = true
                        extra.replaceAll { if (it.toolCallId == null) it else it.copy(content = it.content.take(it.content.length / 3)) }
                    }
                    e is FireworksException.ContextLengthExceeded && extra.isEmpty() ->
                        base = requests.afterOverflow(e) ?: throw requests.explain(e)
                    offer && round == 0 && e.refusesTools() -> {
                        withoutTools += chat.modelId
                        useTools = false
                        base = requests.withoutTools(base)
                        if (goWithoutTools()) return
                    }
                    // Certains modèles exigent leur réflexion entre deux appels d'outils.
                    extra.isNotEmpty() && !withReasoning && "reasoning" in e.message.orEmpty().lowercase() -> withReasoning = true
                    else -> throw e
                }
                continue
            }
            if (calls.isEmpty() || !offer) {
                val review = if (offerEdits) edits!!.review(requests.roomForResults(extra, 1)) else null
                if (review != null) {
                    if (content.isNotBlank()) {
                        extra += ApiMessage("assistant", content.toString())
                        reported = true
                    }
                    extra += ApiMessage("user", review)
                    edits!!.nextRound()
                    if (!reported) buffer.restart()
                    buffer.showStatus("Relecture des modifications…")
                    continue
                }
                buffer.keepLastText()
                break
            }
            extra += ApiMessage(
                "assistant", content.toString(), toolCalls = calls, reasoning = reasoning.toString(),
            )
            val editing = edits != null && calls.any { edits.handles(it.name) }
            var room = requests.roomForResults(extra, calls.size)
            if (editing && room < EditSession.COMFORT_CHARS) {
                base = requests.lighten(base)
                // Les anciens résultats peuvent être redemandés; les étapes récentes servent encore.
                val old = extra.dropLast(1).indexOfLast { it.toolCalls.isNotEmpty() }
                for (i in 0 until old) extra[i] = extra[i].let { if (it.toolCallId != null && it.content.length > 300) it.copy(content = REMOVED_RESULT) else it }
                room = requests.roomForResults(extra, calls.size)
            }
            for (call in calls) {
                extra += when {
                    edits != null && edits.handles(call.name) -> edits.run(call, room, webRead = web?.trace != null, buffer::showStatus)
                    web != null -> { web.run(call, room, buffer::showStatus) }
                    else -> ApiMessage("tool", "Outil inconnu : ${call.name}.", toolCallId = call.id)
                }
            }
            if (editing) edits!!.nextRound()
            if (!editing) buffer.nextRound() else if (!reported) buffer.restart()
            if (calls.any { edits == null || !edits.handles(it.name) }) webRounds++
            round++
        }
    }

    /**
     * Demande de changement à un modèle sans outils: s'il confirme que c'en est une, [TextEditor] relit toute la conversation.
     * @return false = simple question, à traiter comme d'habitude.
     */
    private suspend fun editWithoutTools(
        key: String, chat: Chat, history: List<Message>, edits: EditSession, outcome: Outcome, buffer: Buffer,
    ): Boolean {
        val aside = history.takeLastWhile { it.id.isEmpty() }
        val question = aside.lastOrNull()?.content.orEmpty()
        if (!AsideText.mayAskChange(question, followUp = aside.size > 1)) return false
        val earlier = aside.dropLast(1).takeLast(4)
        // Une suite (« oui, fais-le ») ne se comprend qu'avec ce qui précède.
        val request = if (earlier.isEmpty()) question else {
            earlier.joinToString("\n") { (if (it.role == Role.USER) "Utilisateur : " else "IA : ") + it.content.take(3000) } + "\nUtilisateur, maintenant : " + question
        }
        val info = modelInfo(chat.modelId)
        val api = apis[Provider.fromModelId(chat.modelId)]
        val verdict = StringBuilder()
        api.streamChat(
            key,
            auxiliaryRequest(
                chat.modelId, info,
                listOf(
                    ApiMessage(
                        "user",
                        "Un utilisateur parle d'une conversation (ou d'une histoire) déjà écrite :\n<demande>\n$request\n</demande>\n\n" +
                            "Demande-t-il de changer le texte des messages déjà écrits, ou pose-t-il seulement une question ou demande-t-il un avis ? " +
                            "Réponds par un seul mot : CHANGER ou QUESTION.",
                    ),
                ),
                GenParams(temperature = 0.0, maxTokens = 2000),
            ),
        ).collect { if (it is StreamEvent.ContentDelta) verdict.append(it.text) }
        if ("CHANGER" !in verdict.toString().replace(CompactionText.THINK, "").uppercase()) return false
        val editor = TextEditor(chat.modelId, info, chat.systemPromptText, contextLimit(chat.modelId), usageOf(chat, history).charsPerToken) {
            api.streamChat(key, it)
        }
        val report = editor.edit(edits.desk, request, buffer::showStatus)
        edits.partial = editor.partial
        outcome.finishReason = "stop"
        buffer.showStatus(null)
        buffer.appendContent(report.ifBlank { if (edits.desk.changed.isEmpty()) "Je n'ai rien trouvé à changer." else "C'est fait." })
        return true
    }

    private fun emptyAnswer(text: StreamingText, finishReason: String?): String? = when {
        text.content.isNotEmpty() -> null
        finishReason == "length" -> "Coupé pendant la réflexion: augmente les tokens max."
        else -> "Réponse vide du modèle."
    }

    private fun failureText(e: Throwable): String = (e as? FireworksException)?.toUserMessage()
        ?: (e as? CompactionException)?.message
        ?: "Erreur inattendue: ${e.message ?: e::class.java.simpleName}"

    /** @return true si la réponse est complète. */
    private suspend fun stream(chat: Chat, history: List<Message>, placeholder: Message): Boolean {
        val id = placeholder.id
        val buffer = Buffer()
        // Le fournisseur se déduit du modèle du chat, quel que soit le mode actif dans les Réglages.
        val provider = Provider.fromModelId(chat.modelId)
        val outcome = Outcome()
        var failure: Throwable? = null
        var cancelled: CancellationException? = null

        var session: WebSession? = null

        _streaming.update { it + (id to StreamingText("", "")) }
        try {
            currentCoroutineContext().ensureActive()
            val key = settings.apiKey(provider)?.takeIf { it.isNotBlank() }
                ?: throw FireworksException.Unauthorized("Clé API manquante")
            session = webSession(history)
            coroutineScope {
                val ticker = launch {
                    var sinceCheckpoint = 0L
                    while (true) {
                        delay(publishIntervalMs)
                        sinceCheckpoint += publishIntervalMs
                        val snap = buffer.takeIfDirty()
                        if (snap != null) _streaming.update { it + (id to snap) }
                        if (snap != null && sinceCheckpoint >= checkpointIntervalMs) {
                            sinceCheckpoint = 0
                            try {
                                chats.updateStreaming(id, snap.content, snap.reasoning.ifEmpty { null })
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // Un checkpoint raté n'interrompt pas la génération.
                            }
                        }
                    }
                }
                try {
                    converse(key, chat, history, provider, ChatRequests(chat, history, provider), session, buffer, outcome)
                } finally {
                    ticker.cancel()
                }
            }
        } catch (e: CancellationException) {
            cancelled = e
        } catch (e: Throwable) {
            failure = e
        }

        val failed = failure
        val interrupted = cancelled
        val usageFinal = outcome.usage
        val finishFinal = outcome.finishReason
        withContext(NonCancellable) {
            val final = buffer.snapshot()
            var status = MessageStatus.COMPLETE
            var error: String? = null
            val fwFailure = failed as? FireworksException
            when {
                interrupted != null -> status = MessageStatus.INTERRUPTED
                else -> {
                    error = failed?.let(::failureText) ?: emptyAnswer(final, finishFinal)
                    if (error != null) status = MessageStatus.ERROR
                }
            }
            // Deux écritures indépendantes: si la 1re échoue, le statut final est quand même tenté.
            var saveError: Exception? = null
            try {
                chats.updateStreaming(id, final.content, final.reasoning.ifEmpty { null })
            } catch (e: Exception) {
                saveError = e
            }
            try {
                session?.trace?.let { chats.setWeb(id, it) }
            } catch (e: Exception) {
                saveError = saveError ?: e
            }
            try {
                chats.finishMessage(
                    messageId = id,
                    status = status,
                    finishReason = finishFinal,
                    error = error,
                    promptTokens = usageFinal?.promptTokens,
                    completionTokens = usageFinal?.completionTokens,
                    reasoningTokens = usageFinal?.reasoningTokens,
                )
            } catch (e: Exception) {
                saveError = saveError ?: e
            }
            saveError?.let {
                _events.tryEmit(
                    EngineEvent.Error(
                        "Impossible d'enregistrer la réponse: ${it.message ?: it::class.java.simpleName}", chat.id,
                    ),
                )
            }
            _streaming.update { it - id }

            if (failed != null) {
                if (fwFailure is FireworksException.Unauthorized) {
                    _events.tryEmit(EngineEvent.Unauthorized)
                } else {
                    _events.tryEmit(EngineEvent.Error(error ?: "Erreur inattendue", chat.id))
                }
                if (fwFailure is FireworksException.ModelNotFound) refreshModelsInBackground(provider)
            } else if (status == MessageStatus.ERROR) {
                _events.tryEmit(EngineEvent.Error(error ?: "Erreur inattendue", chat.id))
            }
        }
        interrupted?.let { throw it }
        return failed == null
    }

    private fun refreshModelsInBackground(provider: Provider) {
        scope.launch {
            try {
                models.refresh(provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sans effet: l'utilisateur pourra relancer le rafraîchissement.
            }
        }
    }

    private companion object {
        const val REMOVED_RESULT = "[Résultat retiré pour faire de la place. Refais l'appel si tu en as encore besoin.]"
        const val BUSY_MESSAGE = "Une réponse est déjà en cours dans cette conversation."
        const val NOTHING_TO_COMPACT = "Rien à compacter pour l'instant : les deux derniers échanges sont toujours gardés entiers."
    }
}
