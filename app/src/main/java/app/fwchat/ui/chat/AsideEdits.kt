package app.fwchat.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.fwchat.domain.EditBatch
import app.fwchat.domain.EditState
import app.fwchat.domain.MessageEdit
import app.fwchat.domain.Role
import app.fwchat.domain.TextDiff
import app.fwchat.domain.ThreadItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Ce que les cartes de modifications savent du chat affiché. */
@Immutable
internal class EditsContext(
    val batches: List<EditBatch> = emptyList(),
    val thread: List<ThreadItem> = emptyList(),
    /** Annule ces modifications; true = même si le texte a encore changé depuis. */
    val onUndo: (List<String>, Boolean) -> Unit = { _, _ -> },
    val onGoTo: (String) -> Unit = {},
)

internal fun editsTitle(messages: Int, summary: Boolean): String = when {
    messages == 0 -> "Résumé du début corrigé"
    messages == 1 -> "1 message modifié"
    else -> "$messages messages modifiés"
} + if (summary && messages > 0) ", et le résumé" else ""

private fun EditBatch.of(state: EditState) = edits.filter { it.state == state }

/** Résultat d'une demande: annuler en un geste, ou voir chaque changement. */
@Composable
internal fun EditBatchCard(batch: EditBatch, context: EditsContext, modifier: Modifier = Modifier, showRequest: Boolean = false) {
    var open by rememberSaveable(batch.id) { mutableStateOf(false) }
    val active = batch.of(EditState.ACTIVE)
    val changed = batch.of(EditState.CHANGED)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (batch.undone) "Modifications annulées" else editsTitle(batch.messages, batch.edits.any { it.summary }),
                style = MaterialTheme.typography.titleMedium,
            )
            if (showRequest) {
                Text("${dateOf(batch.createdAt)} · ${batch.request}", style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (batch.partial && !batch.undone) {
                Text("Tout n'a peut-être pas été revu : relis, ou refais la demande.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (changed.isNotEmpty()) {
                Text(
                    if (changed.size == 1) "1 texte a encore changé depuis : le rétablir effacerait ce changement."
                    else "${changed.size} textes ont encore changé depuis : les rétablir effacerait ces changements.",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (active.isNotEmpty()) {
                    OutlinedButton(onClick = { context.onUndo(active.map { it.id }, false) }, Modifier.heightIn(min = 48.dp)) { Text("Annuler") }
                } else if (changed.isNotEmpty()) {
                    OutlinedButton(onClick = { context.onUndo(changed.map { it.id }, true) }, Modifier.heightIn(min = 48.dp)) { Text("Rétablir quand même") }
                }
                TextButton(onClick = { open = !open }, Modifier.heightIn(min = 48.dp)) { Text(if (open) "Masquer" else "Voir") }
            }
            if (open) {
                for (edit in batch.edits) {
                    HorizontalDivider()
                    EditDiff(edit, context)
                }
            }
        }
    }
}

@Composable
private fun EditDiff(edit: MessageEdit, context: EditsContext) {
    val index = if (edit.summary) -1 else context.thread.indexOfFirst { it.message.id == edit.targetId }
    val label = when {
        edit.summary -> "Résumé du début"
        index < 0 -> "Message d'une autre branche"
        else -> "Message ${index + 1} · " + if (context.thread[index].message.role == Role.USER) "toi" else "IA"
    }
    val colors = MaterialTheme.colorScheme
    val text = remember(edit.before, edit.after, colors) {
        buildAnnotatedString {
            var removed = false
            for (p in TextDiff.excerpt(TextDiff.diff(edit.before, edit.after))) {
                // L'ancien et le nouveau texte ne se collent pas.
                if (removed && p.kind == TextDiff.Kind.ADDED) append(' ')
                removed = p.kind == TextDiff.Kind.REMOVED
                when (p.kind) {
                TextDiff.Kind.SAME -> append(p.text)
                TextDiff.Kind.REMOVED -> withStyle(
                    SpanStyle(background = colors.errorContainer, color = colors.onErrorContainer, textDecoration = TextDecoration.LineThrough),
                ) { append(p.text) }
                TextDiff.Kind.ADDED -> withStyle(SpanStyle(background = colors.primaryContainer, color = colors.onPrimaryContainer)) { append(p.text) }
                }
            }
        }
    }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label, style = MaterialTheme.typography.labelLarge,
                color = if (index >= 0) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
                    .then(if (index >= 0) Modifier.clickable(onClickLabel = "Aller au message") { context.onGoTo(edit.targetId) } else Modifier)
                    .padding(vertical = 12.dp),
            )
            when (edit.state) {
                EditState.ACTIVE -> TextButton(onClick = { context.onUndo(listOf(edit.id), false) }) { Text("Rétablir") }
                EditState.CHANGED -> TextButton(onClick = { context.onUndo(listOf(edit.id), true) }) { Text("Rétablir quand même") }
                EditState.REVERTED -> Text("Rétabli", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                EditState.GONE -> Text("Supprimé depuis", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private val DATE = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.FRANCE)
private fun dateOf(at: Long): String = DATE.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

/** Entrée de menu: null = aucun lot annulable. */
internal fun undoMenuDetail(batches: List<EditBatch>): String? = batches.filter { !it.undone }.takeIf { it.isNotEmpty() }?.let { list ->
    val last = list.first()
    "${dateOf(last.createdAt)} · " + (if (last.messages == 0) "résumé" else "${last.messages} message${if (last.messages > 1) "s" else ""}") +
        if (list.size > 1) " · ${list.size - 1} plus ancienne${if (list.size > 2) "s" else ""}" else ""
}

/** Rien tant que `/btw` n'a pas modifié ce chat. */
@Composable
internal fun UndoEditsMenuItem(batches: List<EditBatch>, onClick: () -> Unit) {
    val detail = undoMenuDetail(batches) ?: return
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 6.dp)) {
                Text("Annuler les modifications de /btw")
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        onClick = onClick,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditsSheet(context: EditsContext, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { EditsSheetContent(context) }
}

@Composable
internal fun EditsSheetContent(context: EditsContext) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text("Modifications de /btw", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp, bottom = 12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f, fill = false).padding(bottom = 24.dp)) {
            items(context.batches, key = { it.id }) { EditBatchCard(it, context, showRequest = true) }
        }
    }
}

/** Amène le message [position] du fil en haut de l'écran. Un message occupe un nombre variable d'éléments: recherche par leurs clés. */
internal suspend fun LazyListState.scrollToMessage(thread: List<ThreadItem>, position: Int) {
    val order = HashMap<String, Int>()
    thread.forEachIndexed { i, t -> order[t.message.id] = i }
    var low = 0
    var high = layoutInfo.totalItemsCount - 1
    while (low < high) {
        val middle = (low + high) / 2
        scrollToItem(middle)
        val at = layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
            if (item.index < middle) null
            else (item.key as? String)?.takeIf { it.startsWith("m:") }?.let { order[it.removePrefix("m:").substringBefore(':')] }?.let { item.index to it }
        }
        when {
            // En bas de liste, l'élément demandé peut ne pas être le premier visible.
            at == null -> return
            at.second < position -> low = maxOf(middle + 1, at.first + 1).coerceAtMost(high)
            else -> high = middle
        }
    }
    scrollToItem(low)
}
