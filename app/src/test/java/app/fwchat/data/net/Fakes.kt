package app.fwchat.data.net

import app.fwchat.data.prefs.SecretStore
import app.fwchat.data.prefs.UnreadableSecretException
import app.fwchat.domain.AppDefaults
import app.fwchat.domain.AppSettings
import app.fwchat.domain.Chat
import app.fwchat.domain.ChatRepository
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.ChatSummary
import app.fwchat.domain.ChatApi
import app.fwchat.domain.PlanInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.GenParams
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelRepository
import app.fwchat.domain.Role
import app.fwchat.domain.SettingsRepository
import app.fwchat.domain.StreamEvent
import app.fwchat.domain.SystemPrompt
import app.fwchat.domain.ThreadItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

class InMemorySecretStore(var value: String? = null) : SecretStore {
    /** Simule un blob présent mais illisible (clé Keystore perdue). */
    var unreadable = false
    var writes = 0
    override suspend fun read(): String? {
        if (unreadable) throw UnreadableSecretException()
        return value
    }
    override suspend fun write(secret: String?) { writes++; value = secret; unreadable = false }
}

class FakeSettings(
    key: String? = "fw_test_key",
    flKey: String? = null,
    active: Provider = Provider.FIREWORKS,
) : SettingsRepository {
    private val keys = mutableMapOf(Provider.FIREWORKS to key, Provider.FEATHERLESS to flKey)
    private val state = MutableStateFlow(snapshot(active, AppDefaults.GEN_PARAMS))
    /** Clé Fireworks (compat des anciens tests). */
    var key: String?
        get() = keys[Provider.FIREWORKS]
        set(v) { keys[Provider.FIREWORKS] = v; state.value = snapshot(state.value.activeProvider, state.value.defaultParams) }

    private fun snapshot(active: Provider, params: GenParams): AppSettings {
        val withKey = Provider.entries.filter { !keys[it].isNullOrBlank() }.toSet()
        return AppSettings(withKey.isNotEmpty(), null, null, params, active, withKey)
    }

    override val settings: Flow<AppSettings> = state
    override suspend fun apiKey(provider: Provider): String? = keys[provider]
    override suspend fun setApiKey(provider: Provider, key: String?) {
        keys[provider] = key
        state.value = snapshot(state.value.activeProvider, state.value.defaultParams)
    }
    override suspend fun setActiveProvider(provider: Provider) { state.value = snapshot(provider, state.value.defaultParams) }
    override suspend fun setDefaultModel(provider: Provider, modelId: String?) = Unit
    override suspend fun setDefaultSystemPrompt(promptId: String?) = Unit
    override suspend fun setModelFilter(filter: app.fwchat.domain.ModelFilter) { state.value = state.value.copy(modelFilter = filter) }
    override suspend fun setAutoCompact(enabled: Boolean) { state.value = state.value.copy(autoCompact = enabled) }
    override suspend fun setWebSearch(enabled: Boolean) {
        state.value = state.value.copy(webSearch = enabled, webNoticeAccepted = enabled || state.value.webNoticeAccepted)
    }
    override suspend fun setDefaultParams(params: GenParams) { state.value = state.value.copy(defaultParams = params) }
}

class FakeModelRepository : ModelRepository {
    var refreshCount = 0
    val refreshed = mutableListOf<Provider?>()
    val list = MutableStateFlow<List<ModelInfo>>(emptyList())
    override val models: Flow<List<ModelInfo>> = list
    override fun modelsFor(provider: Provider): Flow<List<ModelInfo>> = models
    override val plan: Flow<PlanInfo?> = MutableStateFlow(null)
    override suspend fun refresh(provider: Provider?): Result<Unit> { refreshCount++; refreshed += provider; return Result.success(Unit) }
    override suspend fun refreshPlan(): Result<PlanInfo?> = Result.success(null)
    override suspend fun refreshIfStale(provider: Provider, maxAgeMs: Long): Result<Unit> = refresh(provider)
}

class InMemoryModelCache(var stored: List<ModelInfo>? = null) : ModelCache {
    var writes = 0
    override suspend fun read(): List<ModelInfo>? = stored
    override suspend fun write(models: List<ModelInfo>) { stored = models; writes++ }
}

/** API scriptée: chaque appel de streamChat appelle [handler] et enregistre la requête. */
class FakeChatApi(override val provider: Provider = Provider.FIREWORKS) : ChatApi {
    var keys = mutableListOf<String>()
    var planResult: PlanInfo? = null
    override suspend fun plan(apiKey: String): PlanInfo? = planResult
    val requests = mutableListOf<ChatRequest>()
    var handler: (ChatRequest) -> Flow<StreamEvent> = { emptyFlow() }
    var models: List<ModelInfo> = emptyList()
    var listError: Throwable? = null
    var listCalls = 0

    override suspend fun listModels(apiKey: String): List<ModelInfo> {
        listCalls++
        listError?.let { throw it }
        return models
    }

    override fun streamChat(apiKey: String, request: ChatRequest): Flow<StreamEvent> {
        requests += request
        keys += apiKey
        return handler(request)
    }
}

/** ChatRepository en mémoire: seule la partie utilisée par le moteur est implémentée. */
class FakeChatRepository : ChatRepository {
    val chats = LinkedHashMap<String, Chat>()
    val messages = LinkedHashMap<String, Message>()
    var updateStreamingCalls = 0
    /** Si non null, [updateStreaming] lève cette exception (après avoir compté l'appel). */
    var updateStreamingError: Exception? = null
    /** Si non null, [addUserMessage] et [editUserAsBranch] lèvent cette exception. */
    var writeError: Exception? = null
    /** Exécuté APRÈS le commit du placeholder, avant le retour (simule le délai commit Room -> retour). */
    var afterPlaceholderCommitted: (suspend () -> Unit)? = null
    var recoverCalls = 0
    private var seq = 0
    private var clock = 1000L

    private fun nextId(prefix: String) = "$prefix${++seq}"
    private fun now() = ++clock

    fun addChat(
        modelId: String = "accounts/fireworks/models/m",
        systemPrompt: String? = null,
        params: GenParams = GenParams(maxTokens = 100),
    ): String {
        val id = nextId("c")
        chats[id] = Chat(id, "", modelId, systemPrompt?.let { "p" }, systemPrompt, params, null, now(), now())
        return id
    }

    fun add(chatId: String, parent: String?, role: Role, content: String, status: MessageStatus = MessageStatus.COMPLETE): Message {
        val m = Message(
            id = nextId("m"), chatId = chatId, parentId = parent, role = role, content = content, reasoning = null,
            selectedChildId = null, createdAt = now(), updatedAt = now(), modelId = null, status = status,
            finishReason = null, error = null, edited = false, promptTokens = null, completionTokens = null,
            reasoningTokens = null,
        )
        messages[m.id] = m
        if (parent == null) {
            chats[chatId] = chats.getValue(chatId).copy(selectedRootId = m.id)
        } else {
            messages[parent] = messages.getValue(parent).copy(selectedChildId = m.id)
        }
        return m
    }

    fun msg(id: String) = messages.getValue(id)
    fun children(parentId: String?, chatId: String) =
        messages.values.filter { it.chatId == chatId && it.parentId == parentId }.sortedBy { it.createdAt }
    fun assistants(chatId: String) = messages.values.filter { it.chatId == chatId && it.role == Role.ASSISTANT }

    override fun observeChatSummaries(query: String): Flow<List<ChatSummary>> = emptyFlow()
    override fun observeChat(chatId: String): Flow<Chat?> = emptyFlow()
    override fun observeThread(chatId: String): Flow<List<ThreadItem>> = emptyFlow()

    override suspend fun getChat(chatId: String) = chats[chatId]
    override suspend fun getMessage(messageId: String) = messages[messageId]

    override suspend fun getActivePath(chatId: String): List<Message> {
        val chat = chats[chatId] ?: return emptyList()
        val out = ArrayList<Message>()
        var cur: Message? = (chat.selectedRootId ?: children(null, chatId).lastOrNull()?.id)?.let { messages[it] }
        while (cur != null) {
            out += cur
            val kids = children(cur.id, chatId)
            cur = (cur.selectedChildId ?: kids.lastOrNull()?.id)?.let { messages[it] }
        }
        return out
    }

    override suspend fun createChat(modelId: String, systemPrompt: SystemPrompt?, params: GenParams): String = TODO()
    override suspend fun renameChat(chatId: String, title: String) = TODO()
    override suspend fun deleteChat(chatId: String) {
        chats.remove(chatId)
        messages.keys.filter { messages.getValue(it).chatId == chatId }.forEach { messages.remove(it) }
    }
    override suspend fun updateChatSettings(chatId: String, modelId: String?, params: GenParams?) {
        val c = chats.getValue(chatId)
        chats[chatId] = c.copy(modelId = modelId ?: c.modelId, params = params ?: c.params)
    }
    override suspend fun fork(chatId: String, uptoMessageId: String): String = TODO()

    override suspend fun addUserMessage(chatId: String, parentId: String?, content: String, images: List<String>): Message {
        writeError?.let { throw it }
        return add(chatId, parentId, Role.USER, content).copy(images = images).also { messages[it.id] = it }
    }

    override suspend fun addAssistantPlaceholder(chatId: String, parentId: String, modelId: String): Message {
        val created = add(chatId, parentId, Role.ASSISTANT, "", MessageStatus.STREAMING).let {
            messages[it.id] = it.copy(modelId = modelId); messages.getValue(it.id)
        }
        afterPlaceholderCommitted?.invoke()
        return created
    }

    // Comme Room: une mise à jour sur une ligne disparue (chat supprimé) est sans effet.
    override suspend fun updateStreaming(messageId: String, content: String, reasoning: String?) {
        updateStreamingCalls++
        updateStreamingError?.let { throw it }
        messages[messageId]?.let { messages[messageId] = it.copy(content = content, reasoning = reasoning) }
    }

    override suspend fun finishMessage(
        messageId: String, status: MessageStatus, finishReason: String?, error: String?,
        promptTokens: Int?, completionTokens: Int?, reasoningTokens: Int?,
    ) {
        val m = messages[messageId] ?: return
        messages[messageId] = m.copy(
            status = status, finishReason = finishReason, error = error,
            promptTokens = promptTokens, completionTokens = completionTokens, reasoningTokens = reasoningTokens,
            updatedAt = now(),
        )
    }

    override suspend fun setWeb(messageId: String, web: app.fwchat.domain.WebTrace) { messages[messageId]?.let { messages[messageId] = it.copy(web = web) } }
    override suspend fun editInPlace(messageId: String, content: String, images: List<String>?) = TODO()

    override suspend fun editUserAsBranch(messageId: String, newContent: String, images: List<String>?): Message {
        writeError?.let { throw it }
        val old = messages.getValue(messageId)
        return add(old.chatId, old.parentId, Role.USER, newContent).copy(images = images ?: old.images).also { messages[it.id] = it }
    }

    override suspend fun addAssistantSibling(messageId: String, modelId: String): Message {
        val old = messages.getValue(messageId)
        return addAssistantPlaceholder(old.chatId, old.parentId!!, modelId)
    }

    override suspend fun selectSibling(messageId: String) = TODO()
    override suspend fun deleteSubtree(messageId: String) = TODO()
    val batches = mutableListOf<app.fwchat.domain.EditBatch>()
    override suspend fun applyEdits(chatId: String, request: String, partial: Boolean, edits: List<app.fwchat.domain.PlannedEdit>): app.fwchat.domain.AppliedEdits {
        writeError?.let { throw it }
        val done = edits.filter { e ->
            if (e.summary) { compactions.edit(e.targetId, e.after); return@filter true }
            val m = messages[e.targetId]?.takeIf { it.content == e.before && it.status != MessageStatus.STREAMING } ?: return@filter false
            messages[m.id] = m.copy(content = e.after, edited = true, updatedAt = now())
            true
        }
        val batch = app.fwchat.domain.EditBatch(
            nextId("b"), chatId, request, now(), partial,
            done.map { app.fwchat.domain.MessageEdit(nextId("e"), it.targetId, it.summary, it.before, it.after, app.fwchat.domain.EditState.ACTIVE) },
        ).takeIf { done.isNotEmpty() }
        batch?.let { batches += it }
        return app.fwchat.domain.AppliedEdits(batch, edits.size - done.size)
    }
    override suspend fun recoverInterrupted() {
        recoverCalls++
        messages.keys.toList().forEach { id ->
            val m = messages.getValue(id)
            if (m.status == MessageStatus.STREAMING) messages[id] = m.copy(status = MessageStatus.INTERRUPTED)
        }
    }
    val compactions = app.fwchat.domain.MemCompactions(::now)
    override fun observeCompactions(chatId: String) = compactions.observe(chatId)
    override suspend fun getCompactions(chatId: String) = compactions.of(chatId)
    override suspend fun saveCompaction(anchorMessageId: String, kind: app.fwchat.domain.CompactionKind, summary: String, model: String) =
        compactions.save(msg(anchorMessageId).chatId, anchorMessageId, kind, summary, model)
    override suspend fun editCompaction(id: String, summary: String) = compactions.edit(id, summary)
    override suspend fun deleteCompaction(id: String) = compactions.delete(id)

    override suspend fun cleanImages() = Unit
    override suspend fun exportBackup(out: java.io.OutputStream) = TODO()
    override suspend fun importBackup(input: java.io.InputStream, replace: Boolean) = TODO()
}
