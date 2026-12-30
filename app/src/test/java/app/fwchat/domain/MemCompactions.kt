package app.fwchat.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Compactages en memoire, communs aux faux depots. */
class MemCompactions(private val now: () -> Long = { 0L }) {
    val all = MutableStateFlow<List<Compaction>>(emptyList())
    private var seq = 0

    fun observe(chatId: String): Flow<List<Compaction>> = all.map { list -> list.filter { it.chatId == chatId } }
    fun of(chatId: String) = all.value.filter { it.chatId == chatId }
    fun save(chatId: String, anchor: String, kind: CompactionKind, summary: String, model: String): Compaction {
        val t = now()
        val c = Compaction("k${++seq}", chatId, anchor, kind, summary, model, t, t)
        all.value = all.value.filter { it.anchorMessageId != anchor } + c
        return c
    }
    fun edit(id: String, summary: String) {
        all.value = all.value.map { if (it.id == id) it.copy(summary = summary, updatedAt = now()) else it }
    }
    fun delete(id: String) { all.value = all.value.filter { it.id != id } }
}
