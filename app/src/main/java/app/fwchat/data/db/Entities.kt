package app.fwchat.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.PromptFamily
import app.fwchat.domain.Role

@Entity(tableName = "chats", indices = [Index("updatedAt")])
data class ChatEntity(
    @PrimaryKey val id: String,
    val title: String,
    /** Titre sans accents ni casse, maintenu à l'écriture; sert à la recherche (LIKE). */
    val titleNormalized: String,
    val modelId: String,
    val systemPromptName: String?,
    val systemPromptText: String?,
    /** GenParams sérialisé en JSON. */
    val paramsJson: String,
    val selectedRootId: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatEntity::class,
            parentColumns = ["id"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("chatId", "createdAt")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    /** Pas de clé étrangère: l'arbre est géré par la couche repo (suppression de sous-arbre explicite). */
    val parentId: String?,
    val role: Role,
    val content: String,
    val reasoning: String?,
    val selectedChildId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val modelId: String?,
    val status: MessageStatus,
    val finishReason: String?,
    val error: String?,
    val edited: Boolean,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val reasoningTokens: Int?,
    /** Noms de fichiers d'images, séparés par des virgules (vide = aucune). */
    @ColumnInfo(defaultValue = "") val images: String = "",
    /** [app.fwchat.domain.WebTrace] en JSON (vide = aucune recherche). */
    @ColumnInfo(defaultValue = "") val web: String = "",
)

@Entity(
    tableName = "compactions",
    foreignKeys = [
        ForeignKey(
            entity = ChatEntity::class,
            parentColumns = ["id"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("chatId")],
)
data class CompactionEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    /** Dernier message résumé. Pas de clé étrangère: comme l'arbre, géré par la couche repo. */
    val anchorMessageId: String,
    val kind: CompactionKind,
    val summary: String,
    val model: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Lot de modifications `/btw`. */
@Entity(
    tableName = "edit_batches",
    foreignKeys = [
        ForeignKey(
            entity = ChatEntity::class,
            parentColumns = ["id"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("chatId")],
)
data class EditBatchEntity(
    @PrimaryKey val id: String,
    val chatId: String,
    val request: String,
    val partial: Boolean,
    val createdAt: Long,
)

@Entity(
    tableName = "message_edits",
    foreignKeys = [
        ForeignKey(
            entity = EditBatchEntity::class,
            parentColumns = ["id"],
            childColumns = ["batchId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("batchId"), Index("targetId")],
)
data class MessageEditEntity(
    @PrimaryKey val id: String,
    val batchId: String,
    val position: Int,
    /** Message, ou compactage si [summary]. */
    val targetId: String,
    val summary: Boolean,
    val before: String,
    val after: String,
    /** État à rétablir en cas d'annulation. */
    val editedBefore: Boolean,
    val updatedAtBefore: Long,
    val reverted: Boolean,
)

@Entity(tableName = "system_prompts")
data class SystemPromptEntity(
    @PrimaryKey val id: String,
    val name: String,
    val text: String,
    val family: PromptFamily?,
    val createdAt: Long,
    val updatedAt: Long,
)
