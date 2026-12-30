package app.fwchat.data.net

import app.fwchat.domain.ApiImage
import app.fwchat.domain.ApiMessage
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
) : ChatEngine {

    private val _streaming = MutableStateFlow<Map<String, StreamingText>>(emptyMap())
    override val streaming: StateFlow<Map<String, StreamingText>> = _streaming.asStateFlow()

    private val _generating = MutableStateFlow<Set<String>>(emptySet())
    override val generatingChats: StateFlow<Set<String>> = _generating.asStateFlow()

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
    private suspend fun prepareImages(chat: Chat, history: List<Message>): HistoryImages {
        val withImages = history.filter { it.images.isNotEmpty() }
        // Liste de modèles non chargée = on envoie: le serveur tranchera, jamais d'oubli silencieux.
        val vision = withImages.isEmpty() || modelInfo(chat.modelId)?.supportsImageInput != false
        if (withImages.isEmpty() || !vision || planner == null) {
            _droppedImages.update { it - chat.id }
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

    /** Requêtes d'une génération: construit la requête et libère de la place si la conversation ne tient plus. */
    private inner class Requests(private val chat: Chat, private val history: List<Message>, private val provider: Provider) {
        private var context = 0
        private var compacted = false
        private var clamped = false

        suspend fun first(): ChatRequest {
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

        /** Après un refus « contexte dépassé »: nouvelle requête, ou null s'il n'y a plus rien à tenter. */
        suspend fun afterOverflow(e: FireworksException.ContextLengthExceeded): ChatRequest? {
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
            val maxTokens = ContextBudget.clampOutput(usageOf(chat, history).next, context, params.maxTokens)
            return adaptReasoning(request.copy(params = request.params.copy(maxTokens = maxTokens)), provider)
        }

        /** Le compactage ne peut plus aider: dit pourquoi. */
        suspend fun explain(e: FireworksException): Throwable {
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

    // ------------------------------------------------------------------ streaming

    private class Buffer {
        private val content = StringBuilder()
        private val reasoning = StringBuilder()
        private var version = 0L
        private var published = -1L

        @Synchronized
        fun appendContent(s: String) { content.append(s); version++ }

        @Synchronized
        fun appendReasoning(s: String) { reasoning.append(s); version++ }

        @Synchronized
        fun isEmpty() = content.isEmpty() && reasoning.isEmpty()

        @Synchronized
        fun snapshot(): StreamingText = StreamingText(content.toString(), reasoning.toString())

        /** Retourne un snapshot s'il y a du nouveau depuis le dernier appel. */
        @Synchronized
        fun takeIfDirty(): StreamingText? {
            if (version == published) return null
            published = version
            return StreamingText(content.toString(), reasoning.toString())
        }
    }

    /** @return true si la réponse est complète. */
    private suspend fun stream(chat: Chat, history: List<Message>, placeholder: Message): Boolean {
        val id = placeholder.id
        val buffer = Buffer()
        // Le fournisseur se déduit du modèle du chat, quel que soit le mode actif dans les Réglages.
        val provider = Provider.fromModelId(chat.modelId)
        var usage: StreamEvent.Usage? = null
        var finishReason: String? = null
        var failure: Throwable? = null
        var cancelled: CancellationException? = null

        _streaming.update { it + (id to StreamingText("", "")) }
        try {
            currentCoroutineContext().ensureActive()
            val key = settings.apiKey(provider)?.takeIf { it.isNotBlank() }
                ?: throw FireworksException.Unauthorized("Clé API manquante")
            val requests = Requests(chat, history, provider)
            var request = requests.first()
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
                    while (true) {
                        try {
                            apis[provider].streamChat(key, request).collect { ev ->
                                when (ev) {
                                    is StreamEvent.ReasoningDelta -> buffer.appendReasoning(ev.text)
                                    is StreamEvent.ContentDelta -> buffer.appendContent(ev.text)
                                    is StreamEvent.Usage -> usage = ev
                                    is StreamEvent.Finish -> finishReason = ev.reason
                                }
                            }
                            break
                        } catch (e: FireworksException.ContextLengthExceeded) {
                            if (!buffer.isEmpty()) throw e
                            request = requests.afterOverflow(e) ?: throw requests.explain(e)
                        }
                    }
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
        val usageFinal = usage
        val finishFinal = finishReason
        withContext(NonCancellable) {
            val final = buffer.snapshot()
            var status = MessageStatus.COMPLETE
            var error: String? = null
            val fwFailure = failed as? FireworksException
            when {
                interrupted != null -> status = MessageStatus.INTERRUPTED
                failed != null -> {
                    status = MessageStatus.ERROR
                    error = fwFailure?.toUserMessage()
                        ?: (failed as? CompactionException)?.message
                        ?: "Erreur inattendue: ${failed.message ?: failed::class.java.simpleName}"
                }
                final.content.isEmpty() && finishFinal == "length" -> {
                    status = MessageStatus.ERROR
                    error = "Coupé pendant la réflexion: augmente les tokens max."
                }
                final.content.isEmpty() -> {
                    status = MessageStatus.ERROR
                    error = "Réponse vide du modèle."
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
        const val BUSY_MESSAGE = "Une réponse est déjà en cours dans cette conversation."
        const val NOTHING_TO_COMPACT = "Rien à compacter pour l'instant : les deux derniers échanges sont toujours gardés entiers."
    }
}
