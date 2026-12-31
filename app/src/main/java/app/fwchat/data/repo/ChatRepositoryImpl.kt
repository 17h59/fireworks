package app.fwchat.data.repo

import androidx.room.withTransaction
import app.fwchat.data.db.AppDatabase
import app.fwchat.data.db.ChatEntity
import app.fwchat.data.db.CompactionEntity
import app.fwchat.data.DataJson
import app.fwchat.data.db.EditBatchEntity
import app.fwchat.data.db.MessageEditEntity
import app.fwchat.data.db.MessageEntity
import app.fwchat.data.db.SystemPromptEntity
import app.fwchat.data.db.decodeParams
import app.fwchat.data.db.decodeWeb
import app.fwchat.data.db.encodeWeb
import app.fwchat.data.db.joinImages
import app.fwchat.data.db.splitImages
import app.fwchat.data.encodeParams
import app.fwchat.data.db.toDomain
import app.fwchat.data.db.toEntity
import app.fwchat.domain.Chat
import app.fwchat.domain.ChatRepository
import app.fwchat.domain.ChatSummary
import app.fwchat.domain.Compaction
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.AppliedEdits
import app.fwchat.domain.EditBatch
import app.fwchat.domain.EditState
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageEdit
import app.fwchat.domain.PlannedEdit
import app.fwchat.domain.UndoResult
import app.fwchat.domain.placedOn
import app.fwchat.domain.ImageStore
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.PromptFamily
import app.fwchat.domain.Role
import app.fwchat.domain.SystemPrompt
import app.fwchat.domain.ThreadItem
import app.fwchat.domain.WebTrace
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.serialization.SerializationException

/**
 * Implémentation Room de [ChatRepository]. Sémantique des branches: docs/ARCHITECTURE.md.
 *
 * Les horodatages sont strictement croissants par instance (même si [clock] renvoie deux fois la même valeur),
 * ce qui rend déterministes "enfant le plus récent" et le tri des frères.
 */
class ChatRepositoryImpl(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** null = sans images (tests). */
    private val imageStore: ImageStore? = null,
) : ChatRepository {
    private val chats = db.chatDao()
    private val messages = db.messageDao()
    private val prompts = db.systemPromptDao()
    private val compactions = db.compactionDao()
    private val edits = db.editDao()
    private val lastTimestamp = AtomicLong(Long.MIN_VALUE)

    private fun now(): Long = lastTimestamp.updateAndGet { prev -> maxOf(clock(), prev + 1) }

    // ---------------------------------------------------------------- lecture

    override fun observeChatSummaries(query: String): Flow<List<ChatSummary>> =
        chats.observeSummaries(ThreadLogic.searchPattern(query)).distinctUntilChanged()

    override fun observeChat(chatId: String): Flow<Chat?> =
        chats.observe(chatId).map { it?.toDomain() }.distinctUntilChanged()

    override fun observeThread(chatId: String): Flow<List<ThreadItem>> =
        combine(
            messages.observeForChat(chatId),
            chats.observeSelectedRootId(chatId).distinctUntilChanged(),
        ) { entities, rootId ->
            ThreadLogic.activeThread(entities.map { it.toDomain() }, rootId)
        }
            .distinctUntilChanged()
            .flowOn(defaultDispatcher)

    override suspend fun getChat(chatId: String): Chat? = chats.get(chatId)?.toDomain()

    override suspend fun getActivePath(chatId: String): List<Message> {
        val rootId = chats.get(chatId)?.selectedRootId
        return ThreadLogic.activePath(messages.getForChat(chatId).map { it.toDomain() }, rootId)
    }

    override suspend fun getMessage(messageId: String): Message? = messages.get(messageId)?.toDomain()

    // ---------------------------------------------------------------- chats

    override suspend fun createChat(modelId: String, systemPrompt: SystemPrompt?, params: GenParams): String {
        val t = now()
        val chat = Chat(
            id = idGenerator(),
            title = "",
            modelId = modelId,
            systemPromptName = systemPrompt?.name,
            systemPromptText = systemPrompt?.text,
            params = params,
            selectedRootId = null,
            createdAt = t,
            updatedAt = t,
        )
        chats.insert(chat.toEntity())
        return chat.id
    }

    override suspend fun renameChat(chatId: String, title: String) {
        val t = title.trim()
        chats.setTitle(chatId, t, ThreadLogic.normalize(t))
    }

    override suspend fun deleteChat(chatId: String) {
        val columns = db.withTransaction {
            messages.imagesOfChat(chatId).also { chats.delete(chatId) }
        }
        releaseImages(columns.flatMap(::splitImages))
    }

    override suspend fun updateChatSettings(chatId: String, modelId: String?, params: GenParams?) {
        db.withTransaction {
            if (modelId != null) chats.setModel(chatId, modelId)
            if (params != null) chats.setParams(chatId, encodeParams(params))
        }
    }

    override suspend fun fork(chatId: String, uptoMessageId: String): String = db.withTransaction {
        val chat = chats.get(chatId)?.toDomain() ?: throw IllegalArgumentException("Chat introuvable: $chatId")
        val all = messages.getForChat(chatId).map { it.toDomain() }
        val chain = ThreadLogic.ancestorChain(all, uptoMessageId)
        require(chain.isNotEmpty()) { "Message introuvable dans ce chat: $uptoMessageId" }
        val newChatId = idGenerator()
        val clones = ThreadLogic.cloneChain(chain, newChatId, idGenerator)
        val t = now()
        val newChat = chat.copy(
            id = newChatId,
            title = ThreadLogic.forkTitle(chat.title),
            selectedRootId = clones.first().id,
            createdAt = t,
            updatedAt = t,
        )
        chats.insert(newChat.toEntity())
        messages.insertAll(clones.map { it.toEntity() })
        val copies = compactions.getForChat(chatId).mapNotNull { c ->
            val at = chain.indexOfFirst { it.id == c.anchorMessageId }
            if (at < 0) null else c.copy(id = idGenerator(), chatId = newChatId, anchorMessageId = clones[at].id)
        }
        if (copies.isNotEmpty()) compactions.insertAll(copies)
        newChatId
    }

    // ---------------------------------------------------------------- messages

    override suspend fun addUserMessage(chatId: String, parentId: String?, content: String, images: List<String>): Message =
        db.withTransaction {
            val chat = chats.get(chatId) ?: throw IllegalArgumentException("Chat introuvable: $chatId")
            requireParentInChat(chatId, parentId)
            val msg = newMessage(chatId, parentId, Role.USER, content, null, MessageStatus.COMPLETE, images)
            insertAndSelect(msg)
            if (chat.title.isEmpty()) {
                val title = ThreadLogic.titleFrom(content).ifEmpty { if (images.isEmpty()) "" else IMAGE_TITLE }
                if (title.isNotEmpty()) chats.setTitle(chatId, title, ThreadLogic.normalize(title))
            }
            msg
        }

    override suspend fun addAssistantPlaceholder(chatId: String, parentId: String, modelId: String): Message =
        db.withTransaction {
            requireNotNull(chats.get(chatId)) { "Chat introuvable: $chatId" }
            requireParentInChat(chatId, parentId)
            val msg = newMessage(chatId, parentId, Role.ASSISTANT, "", modelId, MessageStatus.STREAMING)
            insertAndSelect(msg)
            msg
        }

    override suspend fun updateStreaming(messageId: String, content: String, reasoning: String?) {
        messages.updateStreaming(messageId, content, reasoning, now())
    }

    override suspend fun finishMessage(
        messageId: String,
        status: MessageStatus,
        finishReason: String?,
        error: String?,
        promptTokens: Int?,
        completionTokens: Int?,
        reasoningTokens: Int?,
    ) {
        db.withTransaction {
            val t = now()
            val changed = messages.finish(
                messageId, status, finishReason, error, promptTokens, completionTokens, reasoningTokens, t,
            )
            if (changed > 0) messages.get(messageId)?.let { chats.touch(it.chatId, t) }
        }
    }

    override suspend fun setWeb(messageId: String, web: WebTrace) = messages.setWeb(messageId, encodeWeb(web))

    override suspend fun editInPlace(messageId: String, content: String, images: List<String>?) {
        val before = db.withTransaction {
            val t = now()
            val previous = messages.get(messageId)?.images.orEmpty()
            if (images != null) messages.setImages(messageId, joinImages(images))
            if (messages.editContent(messageId, content, t) > 0) {
                messages.get(messageId)?.let { chats.touch(it.chatId, t) }
            }
            splitImages(previous)
        }
        if (images != null) releaseImages(before - images.toSet())
    }

    override suspend fun editUserAsBranch(messageId: String, newContent: String, images: List<String>?): Message = db.withTransaction {
        val original = requireMessage(messageId)
        require(original.role == Role.USER) { "Seul un message utilisateur peut être édité en branche" }
        val kept = images ?: splitImages(original.images)
        val msg = newMessage(original.chatId, original.parentId, Role.USER, newContent, null, MessageStatus.COMPLETE, kept)
        insertAndSelect(msg)
        msg
    }

    override suspend fun addAssistantSibling(messageId: String, modelId: String): Message = db.withTransaction {
        val original = requireMessage(messageId)
        require(original.role == Role.ASSISTANT) { "Seul un message assistant peut être régénéré" }
        val msg = newMessage(original.chatId, original.parentId, Role.ASSISTANT, "", modelId, MessageStatus.STREAMING)
        insertAndSelect(msg)
        msg
    }

    override suspend fun selectSibling(messageId: String) {
        db.withTransaction {
            val m = messages.get(messageId) ?: return@withTransaction
            select(m.chatId, m.parentId, m.id)
        }
    }

    override suspend fun deleteSubtree(messageId: String) {
        val names = db.withTransaction {
            val target = messages.get(messageId) ?: return@withTransaction emptyList()
            val all = messages.getForChat(target.chatId).map { it.toDomain() }
            val ids = ThreadLogic.subtreeIds(all, messageId)
            val siblings = ThreadLogic.childrenByParent(all)[target.parentId].orEmpty()
            val fallback = ThreadLogic.fallbackSibling(siblings, messageId)

            ids.chunked(500).forEach {
                messages.deleteByIds(it)
                compactions.deleteByAnchors(it)
                edits.deleteByTargets(it)
            }
            edits.prune(target.chatId, MAX_EDIT_BATCHES)

            if (target.parentId == null) {
                if (chats.get(target.chatId)?.selectedRootId == messageId) {
                    chats.setSelectedRoot(target.chatId, fallback?.id)
                }
            } else {
                val parent = messages.get(target.parentId)
                if (parent != null && parent.selectedChildId == messageId) {
                    messages.setSelectedChild(parent.id, fallback?.id)
                }
            }
            chats.touch(target.chatId, now())
            all.filter { it.id in ids }.flatMap { it.images }
        }
        releaseImages(names)
    }

    // ---------------------------------------------------------------- compactage

    override fun observeCompactions(chatId: String): Flow<List<Compaction>> =
        compactions.observeForChat(chatId).map { list -> list.map { it.toDomain() } }.distinctUntilChanged()

    override suspend fun getCompactions(chatId: String): List<Compaction> = compactions.getForChat(chatId).map { it.toDomain() }

    override suspend fun saveCompaction(anchorMessageId: String, kind: CompactionKind, summary: String, model: String): Compaction =
        db.withTransaction {
            val t = now()
            val c = Compaction(idGenerator(), requireMessage(anchorMessageId).chatId, anchorMessageId, kind, summary, model, t, t)
            compactions.deleteByAnchors(listOf(anchorMessageId))
            compactions.insertAll(listOf(c.toEntity()))
            c
        }

    override suspend fun editCompaction(id: String, summary: String) = compactions.setSummary(id, summary, now())

    override suspend fun deleteCompaction(id: String) = compactions.delete(id)

    // ---------------------------------------------------------------- modifications /btw

    override fun observeEditBatches(chatId: String): Flow<List<EditBatch>> = combine(
        edits.observeBatches(chatId), edits.observeEdits(chatId), messages.observeForChat(chatId), compactions.observeForChat(chatId),
    ) { batches, all, msgs, sums ->
        if (batches.isEmpty()) return@combine emptyList()
        val texts = HashMap<String, String>()
        msgs.associateTo(texts) { it.id to it.content }
        sums.associateTo(texts) { it.id to it.summary }
        val byBatch = all.groupBy { it.batchId }
        batches.mapNotNull { b -> byBatch[b.id]?.let { list -> b.toDomain(list) { texts[it] } } }
    }.distinctUntilChanged().flowOn(defaultDispatcher)

    private fun EditBatchEntity.toDomain(list: List<MessageEditEntity>, current: (String) -> String?) = EditBatch(
        id, chatId, request, createdAt, partial,
        list.map { e ->
            val text = current(e.targetId)
            val state = when {
                e.reverted -> EditState.REVERTED
                text == null -> EditState.GONE
                text == e.after -> EditState.ACTIVE
                else -> EditState.CHANGED
            }
            MessageEdit(e.id, e.targetId, e.summary, e.before, e.after, state)
        },
    )

    override suspend fun applyEdits(chatId: String, request: String, partial: Boolean, edits: List<PlannedEdit>): AppliedEdits =
        db.withTransaction {
            val batch = EditBatchEntity(idGenerator(), chatId, request, partial, now())
            val done = ArrayList<MessageEditEntity>()
            fun record(p: PlannedEdit, edited: Boolean, updatedAt: Long) {
                done += MessageEditEntity(idGenerator(), batch.id, done.size, p.targetId, p.summary, p.before, p.after, edited, updatedAt, false)
            }
            val all = if (edits.any { it.summary }) messages.getForChat(chatId).map { it.toDomain() } else emptyList()
            // Déjà dépassés pour une autre raison: corriger un fait ne les rend pas exacts.
            val stale = compactions.getForChat(chatId).map { it.toDomain() }
                .filter { c -> listOf(c).placedOn(ThreadLogic.ancestorChain(all, c.anchorMessageId)).any { it.stale } }.map { it.id }.toSet()
            for (p in edits.filter { !it.summary }) {
                val m = messages.get(p.targetId)?.takeIf { it.chatId == chatId && it.content == p.before && it.status != MessageStatus.STREAMING }
                    ?: continue
                messages.editContent(m.id, p.after, now())
                record(p, m.edited, m.updatedAt)
            }
            // Après les messages: un résumé corrigé dans le même lot reste valable.
            for (p in edits.filter { it.summary }) {
                val c = compactions.get(p.targetId)?.takeIf { it.chatId == chatId && it.summary == p.before } ?: continue
                compactions.setSummary(c.id, p.after, if (c.id in stale) c.updatedAt else now())
                record(p, false, c.updatedAt)
            }
            if (done.isEmpty()) return@withTransaction AppliedEdits(null, edits.size)
            this.edits.insertBatch(batch)
            this.edits.insertAll(done)
            this.edits.prune(chatId, MAX_EDIT_BATCHES)
            chats.touch(chatId, now())
            AppliedEdits(batch.toDomain(done) { id -> done.first { it.targetId == id }.after }, edits.size - done.size)
        }

    override suspend fun undoEdits(editIds: List<String>, force: Boolean): UndoResult = db.withTransaction {
        val conflicts = ArrayList<String>()
        var restored = 0
        val list = edits.get(editIds).filter { !it.reverted }
        val chatId = list.firstOrNull()?.let { edits.batch(it.batchId) }?.chatId ?: return@withTransaction UndoResult(0, emptyList())
        for (e in list.filter { it.summary }) {
            val c = compactions.get(e.targetId) ?: continue
            if (c.summary != e.after && !force) { conflicts += e.id; continue }
            compactions.setSummary(c.id, e.before, e.updatedAtBefore)
            edits.markReverted(e.id)
            restored++
        }
        val all = messages.getForChat(chatId).map { it.toDomain() }
        val covering = compactions.getForChat(chatId).map { c -> c to ThreadLogic.ancestorChain(all, c.anchorMessageId).mapTo(HashSet()) { it.id } }
        for (e in list.filter { !it.summary }) {
            val m = messages.get(e.targetId) ?: continue
            if (m.status == MessageStatus.STREAMING || (m.content != e.after && !force)) { conflicts += e.id; continue }
            // Un résumé écrit d'après le texte modifié ne correspond plus: il sera signalé comme dépassé.
            val summarized = covering.any { (c, ids) -> m.id in ids && c.updatedAt >= m.updatedAt }
            messages.restore(m.id, e.before, e.editedBefore, if (summarized || m.content != e.after) now() else e.updatedAtBefore)
            edits.markReverted(e.id)
            restored++
        }
        if (restored > 0) chats.touch(chatId, now())
        UndoResult(restored, conflicts)
    }

    override suspend fun recoverInterrupted() {
        messages.markStreamingInterrupted(now())
    }

    // ---------------------------------------------------------------- sauvegarde

    /** Partie JSON de la sauvegarde. */
    internal suspend fun exportAll(): String = db.withTransaction {
        val byChat = messages.getAll().groupBy { it.chatId }
        val compactionsByChat = compactions.getAll().groupBy { it.chatId }
        val file = BackupFile(
            format = BackupFile.FORMAT,
            version = BackupFile.VERSION,
            exportedAt = clock(),
            systemPrompts = prompts.getAll().map {
                BackupPrompt(it.id, it.name, it.text, it.family?.name, it.createdAt, it.updatedAt)
            },
            chats = chats.getAll().map { c ->
                BackupChat(
                    id = c.id,
                    title = c.title,
                    modelId = c.modelId,
                    systemPromptName = c.systemPromptName,
                    systemPromptText = c.systemPromptText,
                    params = decodeParams(c.paramsJson),
                    selectedRootId = c.selectedRootId,
                    createdAt = c.createdAt,
                    updatedAt = c.updatedAt,
                    messages = byChat[c.id].orEmpty().map { it.toBackup() },
                    compactions = compactionsByChat[c.id].orEmpty().map {
                        BackupCompaction(it.id, it.anchorMessageId, it.kind.name, it.summary, it.model, it.createdAt, it.updatedAt)
                    },
                )
            },
        )
        DataJson.encodeToString(BackupFile.serializer(), file)
    }

    /**
     * [replace] = true: efface tous les chats et prompts avant d'importer. false: fusion, les chats et prompts dont l'id
     * existe déjà sont conservés tels quels (ceux du fichier sont ignorés). Lève [IllegalArgumentException] si le fichier
     * est invalide ou d'une version plus récente; dans ce cas rien n'est modifié.
     */
    internal suspend fun importAll(json: String, replace: Boolean) {
        val file = parseBackup(json)
        val before = if (replace) usedImages() else emptySet()
        db.withTransaction {
            if (replace) {
                chats.deleteAll()
                prompts.deleteAll()
            }
            val existingChats = if (replace) emptySet() else chats.getAllIds().toSet()
            val existingPrompts = if (replace) emptySet() else prompts.getAllIds().toSet()

            val newPrompts = file.systemPrompts.filter { it.id !in existingPrompts }.map { it.toEntity() }
            if (newPrompts.isNotEmpty()) prompts.upsertAll(newPrompts)

            for (bc in file.chats) {
                if (bc.id in existingChats) continue
                val msgs = bc.messages.mapNotNull { it.toEntityOrNull(bc.id) }
                val ids = msgs.mapTo(HashSet()) { it.id }
                val roots = msgs.filter { it.parentId == null }.mapTo(HashSet()) { it.id }
                chats.insert(
                    ChatEntity(
                        id = bc.id,
                        title = bc.title,
                        titleNormalized = ThreadLogic.normalize(bc.title),
                        modelId = bc.modelId,
                        systemPromptName = bc.systemPromptName,
                        systemPromptText = bc.systemPromptText,
                        paramsJson = encodeParams(bc.params),
                        selectedRootId = bc.selectedRootId?.takeIf { it in roots },
                        createdAt = bc.createdAt,
                        updatedAt = bc.updatedAt,
                    ),
                )
                msgs.chunked(200).forEach { chunk ->
                    messages.insertAll(chunk.map { m -> m.copy(selectedChildId = m.selectedChildId?.takeIf { it in ids }) })
                }
                compactions.insertAll(
                    bc.compactions.filter { it.anchorMessageId in ids }.map { c ->
                        val kind = CompactionKind.entries.firstOrNull { it.name == c.kind } ?: CompactionKind.DISCUSSION
                        CompactionEntity(c.id, bc.id, c.anchorMessageId, kind, c.summary, c.model, c.createdAt, c.updatedAt)
                    },
                )
            }
        }
        releaseImages(before)
    }

    override suspend fun exportBackup(out: OutputStream) {
        val json = exportAll()
        val names = usedImages()
        withContext(Dispatchers.IO) { BackupArchive.write(out, json, names, imageStore) }
    }

    override suspend fun importBackup(input: InputStream, replace: Boolean) {
        val content = withContext(Dispatchers.IO) { BackupArchive.read(input, imageStore) }
        try {
            importAll(content.json, replace)
        } finally {
            // Images qu'aucun message importé n'utilise: import refusé, ou chat déjà présent lors d'une fusion.
            withContext(NonCancellable) { releaseImages(content.added) }
        }
    }

    // ---------------------------------------------------------------- images

    private suspend fun usedImages(): Set<String> = messages.allImages().flatMapTo(HashSet(), ::splitImages)

    /** Supprime les fichiers [names] que plus aucun message n'utilise (un fork ou une branche peut les partager). */
    private suspend fun releaseImages(names: Collection<String>) {
        if (names.isNotEmpty()) imageStore?.delete(names.toSet() - usedImages())
    }

    override suspend fun cleanImages() {
        imageStore?.deleteOrphans(usedImages())
    }

    // ---------------------------------------------------------------- helpers

    private fun parseBackup(json: String): BackupFile {
        val file = try {
            DataJson.decodeFromString(BackupFile.serializer(), json)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Fichier de sauvegarde invalide", e)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Fichier de sauvegarde invalide", e)
        }
        require(file.format == BackupFile.FORMAT) { "Ce fichier n'est pas une sauvegarde FW Chat" }
        require(file.version in 1..BackupFile.VERSION) { "Version de sauvegarde non supportée: ${file.version}" }
        return file
    }

    private suspend fun requireMessage(id: String): MessageEntity =
        messages.get(id) ?: throw IllegalArgumentException("Message introuvable: $id")

    private suspend fun requireParentInChat(chatId: String, parentId: String?) {
        if (parentId == null) return
        val parent = messages.get(parentId) ?: throw IllegalArgumentException("Message parent introuvable: $parentId")
        require(parent.chatId == chatId) { "Le parent appartient à un autre chat" }
    }

    private fun newMessage(
        chatId: String,
        parentId: String?,
        role: Role,
        content: String,
        modelId: String?,
        status: MessageStatus,
        images: List<String> = emptyList(),
    ): Message {
        val t = now()
        return Message(
            id = idGenerator(),
            chatId = chatId,
            parentId = parentId,
            role = role,
            content = content,
            reasoning = null,
            selectedChildId = null,
            createdAt = t,
            updatedAt = t,
            modelId = modelId,
            status = status,
            finishReason = null,
            error = null,
            edited = false,
            promptTokens = null,
            completionTokens = null,
            reasoningTokens = null,
            images = images,
        )
    }

    private suspend fun insertAndSelect(m: Message) {
        messages.insert(m.toEntity())
        select(m.chatId, m.parentId, m.id)
        chats.touch(m.chatId, m.createdAt)
    }

    private suspend fun select(chatId: String, parentId: String?, messageId: String) {
        if (parentId == null) chats.setSelectedRoot(chatId, messageId) else messages.setSelectedChild(parentId, messageId)
    }
}

private const val IMAGE_TITLE = "Image"
/** Au-delà, les plus anciens lots ne sont plus annulables. */
private const val MAX_EDIT_BATCHES = 20

private fun MessageEntity.toBackup() = BackupMessage(
    id = id,
    parentId = parentId,
    role = role.name,
    content = content,
    reasoning = reasoning,
    selectedChildId = selectedChildId,
    createdAt = createdAt,
    updatedAt = updatedAt,
    modelId = modelId,
    status = status.name,
    finishReason = finishReason,
    error = error,
    edited = edited,
    promptTokens = promptTokens,
    completionTokens = completionTokens,
    reasoningTokens = reasoningTokens,
    images = splitImages(images),
    web = decodeWeb(web),
)

private fun BackupMessage.toEntityOrNull(chatId: String): MessageEntity? {
    val r = Role.entries.firstOrNull { it.name == role } ?: return null
    val s = MessageStatus.entries.firstOrNull { it.name == status } ?: MessageStatus.COMPLETE
    return MessageEntity(
        id = id,
        chatId = chatId,
        parentId = parentId,
        role = r,
        content = content,
        reasoning = reasoning,
        selectedChildId = selectedChildId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        modelId = modelId,
        status = if (s == MessageStatus.STREAMING) MessageStatus.INTERRUPTED else s,
        finishReason = finishReason,
        error = error,
        edited = edited,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        reasoningTokens = reasoningTokens,
        images = joinImages(images),
        web = encodeWeb(web),
    )
}

private fun BackupPrompt.toEntity() = SystemPromptEntity(
    id = id,
    name = name,
    text = text,
    family = family?.let { f -> PromptFamily.entries.firstOrNull { it.name == f } },
    createdAt = createdAt,
    updatedAt = updatedAt,
)
