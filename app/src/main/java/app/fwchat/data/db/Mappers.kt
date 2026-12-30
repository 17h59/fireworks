package app.fwchat.data.db

import app.fwchat.data.DataJson
import app.fwchat.data.decodeParamsOrNull
import app.fwchat.data.encodeParams
import app.fwchat.data.repo.ThreadLogic
import app.fwchat.domain.Chat
import app.fwchat.domain.Compaction
import app.fwchat.domain.GenParams
import app.fwchat.domain.ImageStore
import app.fwchat.domain.Message
import app.fwchat.domain.SystemPrompt
import app.fwchat.domain.WebTrace

/** Paramètres illisibles: repli sur les valeurs par défaut. */
internal fun decodeParams(json: String): GenParams = decodeParamsOrNull(json) ?: GenParams()

internal fun Chat.toEntity() = ChatEntity(
    id = id,
    title = title,
    titleNormalized = ThreadLogic.normalize(title),
    modelId = modelId,
    systemPromptName = systemPromptName,
    systemPromptText = systemPromptText,
    paramsJson = encodeParams(params),
    selectedRootId = selectedRootId,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun ChatEntity.toDomain() = Chat(
    id = id,
    title = title,
    modelId = modelId,
    systemPromptName = systemPromptName,
    systemPromptText = systemPromptText,
    params = decodeParams(paramsJson),
    selectedRootId = selectedRootId,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun Message.toEntity() = MessageEntity(
    id = id,
    chatId = chatId,
    parentId = parentId,
    role = role,
    content = content,
    reasoning = reasoning,
    selectedChildId = selectedChildId,
    createdAt = createdAt,
    updatedAt = updatedAt,
    modelId = modelId,
    status = status,
    finishReason = finishReason,
    error = error,
    edited = edited,
    promptTokens = promptTokens,
    completionTokens = completionTokens,
    reasoningTokens = reasoningTokens,
    images = joinImages(images),
    web = encodeWeb(web),
)

internal fun MessageEntity.toDomain() = Message(
    id = id,
    chatId = chatId,
    parentId = parentId,
    role = role,
    content = content,
    reasoning = reasoning,
    selectedChildId = selectedChildId,
    createdAt = createdAt,
    updatedAt = updatedAt,
    modelId = modelId,
    status = status,
    finishReason = finishReason,
    error = error,
    edited = edited,
    promptTokens = promptTokens,
    completionTokens = completionTokens,
    reasoningTokens = reasoningTokens,
    images = splitImages(images),
    web = decodeWeb(web),
)

internal fun Compaction.toEntity() = CompactionEntity(id, chatId, anchorMessageId, kind, summary, model, createdAt, updatedAt)

internal fun CompactionEntity.toDomain() = Compaction(id, chatId, anchorMessageId, kind, summary, model, createdAt, updatedAt)

internal fun SystemPrompt.toEntity() = SystemPromptEntity(id, name, text, family, createdAt, updatedAt)

internal fun SystemPromptEntity.toDomain() = SystemPrompt(id, name, text, family, createdAt, updatedAt)

internal fun encodeWeb(web: WebTrace?): String = web?.let { DataJson.encodeToString(WebTrace.serializer(), it) }.orEmpty()

/** Illisible = aucune. */
internal fun decodeWeb(column: String): WebTrace? =
    if (column.isEmpty()) null else runCatching { DataJson.decodeFromString(WebTrace.serializer(), column) }.getOrNull()

internal fun joinImages(names: List<String>): String = names.filter { ImageStore.isValidName(it) }.joinToString(",")
internal fun splitImages(column: String): List<String> = if (column.isEmpty()) emptyList() else column.split(',')
