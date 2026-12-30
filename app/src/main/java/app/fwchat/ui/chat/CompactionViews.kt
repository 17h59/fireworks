package app.fwchat.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.CompactionProgress
import app.fwchat.domain.PlacedCompaction
import app.fwchat.domain.shortModelName

/** Entre les messages résumés (au-dessus) et ceux que l'IA lit encore mot pour mot. */
@Composable
internal fun CompactionDivider(messages: Int, stale: Boolean, onClick: () -> Unit) {
    val color = if (stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Lire le résumé", onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f))
        Text(
            "Conversation compactée · $messages messages" + if (stale) "\nRésumé peut-être dépassé" else "",
            style = MaterialTheme.typography.labelMedium,
            color = color,
            textAlign = TextAlign.Center,
        )
        HorizontalDivider(Modifier.weight(1f))
    }
}

internal fun compactionNotes(ui: ChatUiState): List<ComposerNote> =
    if (ui.compaction?.stale == true && ui.compacting == null) {
        listOf(ComposerNote("Un message déjà résumé a été modifié : le résumé que lit l'IA est peut-être faux. Ouvre-le depuis le compteur pour le corriger ou le refaire.", warning = true))
    } else emptyList()

@Composable
internal fun CompactingLine(progress: CompactionProgress) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            "Compactage de la conversation…" + if (progress.total > 1) " ${progress.done + 1}/${progress.total}" else "",
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** null = Auto: le modèle choisit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KindChips(selected: CompactionKind?, onSelect: (CompactionKind?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (kind in listOf(null) + CompactionKind.entries) {
            FilterChip(selected = selected == kind, onClick = { onSelect(kind) }, label = { Text(kind?.label ?: "Auto") })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SummarySheet(
    placed: PlacedCompaction,
    generating: Boolean,
    onSave: (String) -> Unit,
    onRedo: (CompactionKind?) -> Unit,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SummarySheetContent(placed, generating, onSave, onRedo, onUndo)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SummarySheetContent(
    placed: PlacedCompaction,
    generating: Boolean,
    onSave: (String) -> Unit,
    onRedo: (CompactionKind?) -> Unit,
    onUndo: () -> Unit,
) {
    val c = placed.compaction
    var text by rememberSaveable(c.id, stateSaver = BoundedTextSaver) { mutableStateOf(c.summary) }
    var kind by remember(c.id) { mutableStateOf<CompactionKind?>(c.kind) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Résumé de ${placed.anchorIndex + 1} messages", style = MaterialTheme.typography.titleLarge)
        Text(
            if (placed.stale) {
                "Un message résumé a été modifié depuis. Refais le résumé, ou corrige-le puis enregistre."
            } else {
                "C'est ce que l'IA lit à la place du début de la conversation. Tu peux le corriger. Écrit par ${shortModelName(c.model)}."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (placed.stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
            shape = RoundedCornerShape(16.dp),
            textStyle = MaterialTheme.typography.bodyMedium,
        )
        // Résumé dépassé: enregistrer le texte tel quel vaut vérification.
        Button(
            onClick = { onSave(text) },
            enabled = text.isNotBlank() && !generating && (text.trim() != c.summary.trim() || placed.stale),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Enregistrer") }
        KindChips(kind) { kind = it }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onRedo(kind) }, enabled = !generating) { Text("Refaire le résumé") }
            TextButton(onClick = onUndo, enabled = !generating) { Text("Annuler le compactage") }
        }
    }
}
