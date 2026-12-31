package app.fwchat.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideTurn
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.ChatEngine
import app.fwchat.domain.StreamingText
import app.fwchat.ui.markdown.MarkdownText
import app.fwchat.ui.markdown.TextSelection
import app.fwchat.ui.markdown.TextSelectionArea
import app.fwchat.ui.markdown.rememberMarkdownStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class AsideEntry(
    val id: Int,
    val question: String,
    val result: AsideUpdate = AsideUpdate(StreamingText("", "")),
    val running: Boolean = true,
    val stopped: Boolean = false,
    /** Des modifications sont en train d'être enregistrées: il est trop tard pour arrêter. */
    val applying: Boolean = false,
)

@Immutable
data class AsideState(val entries: List<AsideEntry> = emptyList()) {
    val running: Boolean get() = entries.lastOrNull()?.running == true
}

/** Parenthèse `/btw`: vit en mémoire, le temps que la feuille est ouverte. */
class AsideController(private val engine: ChatEngine, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<AsideState?>(null)
    /** null = feuille fermée. */
    val state: StateFlow<AsideState?> = _state.asStateFlow()
    private var job: Job? = null
    private var nextId = 0

    fun open() {
        if (_state.value == null) _state.value = AsideState()
    }

    /** [ask] reçoit les échanges précédents de la parenthèse. */
    fun ask(question: String, ask: (List<AsideTurn>) -> AsideAsk) {
        open()
        if (question.isBlank() || _state.value?.running == true) return
        val turns = _state.value?.entries.orEmpty().map { AsideTurn(it.question, it.result.text.content, it.result.web) }
        val id = nextId++
        _state.update { it?.copy(entries = it.entries + AsideEntry(id, question)) }
        job = scope.launch {
            engine.aside(ask(turns).copy(mayApply = { startApplying(id) })).collect { result -> change(id) { it.copy(result = result) } }
            change(id) { it.copy(running = false, applying = false) }
        }
    }

    /** Repose la dernière question, à la place de sa réponse. */
    fun retry(ask: (List<AsideTurn>, String) -> AsideAsk) {
        val last = _state.value?.entries?.lastOrNull()?.takeIf { !it.running } ?: return
        _state.update { it?.copy(entries = it.entries.dropLast(1)) }
        ask(last.question) { turns -> ask(turns, last.question) }
    }

    fun stop() {
        val before = _state.getAndUpdate { s ->
            s?.copy(entries = s.entries.map { if (it.running && !it.applying) it.copy(running = false, stopped = true) else it })
        }
        if (before?.entries?.lastOrNull()?.applying != true) job?.cancel()
    }

    /** Atomique avec [stop] et [close]: soit tout est enregistré, soit rien. */
    private fun startApplying(id: Int): Boolean {
        change(id) { it.copy(applying = true) }
        return _state.value?.entries?.any { it.id == id && it.applying } == true
    }

    /** Ferme et oublie tout. */
    fun close() {
        job?.cancel()
        _state.value = null
    }

    private fun change(id: Int, block: (AsideEntry) -> AsideEntry) = _state.update { s ->
        s?.copy(entries = s.entries.map { if (it.id == id && it.running) block(it) else it })
    }
}

/** Actions de la feuille. */
@Immutable
internal class AsideActions(
    val onAsk: (String) -> Unit,
    val onRetry: () -> Unit,
    val onStop: () -> Unit,
    val onClose: () -> Unit,
    /** @return true si la copie a réussi. */
    val onCopy: (String) -> Boolean,
    val onInsert: (String) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AsideSheet(state: AsideState, actions: AsideActions, edits: EditsContext = EditsContext()) {
    ModalBottomSheet(onDismissRequest = actions.onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        AsideContent(state, actions, edits)
    }
}

@Composable
internal fun AsideContent(state: AsideState, actions: AsideActions, edits: EditsContext = EditsContext()) {
    var draft by rememberSaveable(stateSaver = BoundedTextSaver) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val following = rememberSaveable { mutableStateOf(true) }
    val selected = remember { mutableStateOf<TextSelection?>(null) }
    val connection = rememberFollowBottom(listState, following) { selected.value?.active == true }
    val style = rememberMarkdownStyle()
    LaunchedEffect(Unit) {
        // `/btw` seul: prêt à écrire. Avec une question, le clavier cacherait la réponse.
        if (state.entries.isEmpty()) runCatching { focus.requestFocus() }
    }
    Column(Modifier.fillMaxWidth().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Question à part", style = MaterialTheme.typography.titleLarge)
            Text(
                "temporaire",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 10.dp, top = 4.dp),
            )
            IconButton(onClick = actions.onClose) { Icon(Icons.Outlined.Close, contentDescription = "Fermer") }
        }
        if (state.entries.isEmpty()) {
            Text(
                "L'IA connaît ta conversation, mais rien de ce qui s'écrit ici n'y sera ajouté. Tu peux aussi lui demander d'en " +
                    "modifier les messages : ces changements-là restent, et s'annulent d'un geste.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
        LazyColumn(
            state = listState,
            // Remonter la liste d'un geste vif ne doit pas fermer la feuille, donc perdre la parenthèse.
            modifier = Modifier.weight(1f, fill = false).nestedScroll(KeepSheet).nestedScroll(connection),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            items(state.entries, key = { it.id }) { entry ->
                Column(Modifier.fillMaxWidth()) {
                    UserBubble(entry.question, style)
                    AsideAnswer(entry, last = entry === state.entries.last(), style, actions, selected, edits)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f).focusRequester(focus),
                placeholder = { Text(if (state.entries.isEmpty()) "Ta question…" else "Autre question…") },
                maxLines = 4,
                shape = RoundedCornerShape(26.dp),
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = composerFieldColors(),
            )
            if (state.running) {
                FilledIconButton(onClick = actions.onStop, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Stop, contentDescription = "Arrêter la réponse")
                }
            } else {
                FilledIconButton(
                    onClick = {
                        actions.onAsk(draft)
                        draft = ""
                        following.value = true
                    },
                    enabled = draft.isNotBlank(),
                    modifier = Modifier.size(52.dp),
                ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Demander") }
            }
        }
    }
}

private object KeepSheet : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = available
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = available
}

@Composable
private fun AsideAnswer(
    entry: AsideEntry,
    last: Boolean,
    style: app.fwchat.ui.markdown.MarkdownStyle,
    actions: AsideActions,
    /** Réponse où du texte est sélectionné: le suivi du bas attend. */
    selected: MutableState<TextSelection?>,
    edits: EditsContext,
) {
    val result = entry.result
    val answer = result.text.content
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun note(text: String) = Text(
        text, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
    if (result.omitted) note("Conversation trop longue : son début n'a pas été lu pour cette question.")
    if (answer.isNotEmpty()) {
        val selection = remember { TextSelection() }
        // Une nouvelle sélection prend le focus: celle d'une autre réponse s'efface.
        LaunchedEffect(selection) {
            snapshotFlow { selection.active }.collect { active -> if (active) selected.value = selection else if (selected.value === selection) selected.value = null }
        }
        TextSelectionArea(selection) {
            MarkdownText(
                text = answer, style = style, streaming = entry.running, resetKey = entry.id, selectable = true,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
    if (entry.running) {
        val status = result.text.status ?: if (answer.isEmpty()) "Réflexion…" else null
        if (status != null) StatusLine(status)
        return
    }
    result.web?.let { WebSources("aside:${entry.id}", it) }
    if (entry.stopped) note(if (result.pending > 0) "Interrompu : aucun message n'a été modifié." else "Interrompu")
    result.edits?.let { e ->
        edits.batches.firstOrNull { it.id == e.batchId }?.let { EditBatchCard(it, edits, Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        if (e.batchId == null) note("Aucun message modifié : ils ont changé pendant la réponse. Refais ta demande.")
        else if (e.skipped > 0) note(if (e.skipped == 1) "1 texte a changé pendant la réponse et n'a pas été modifié." else "${e.skipped} textes ont changé pendant la réponse et n'ont pas été modifiés.")
    }
    if (result.truncated && result.error == null) note("Réponse tronquée (limite de tokens atteinte)")
    result.error?.let {
        Text(
            it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
    Row(Modifier.padding(horizontal = 4.dp)) {
        if (answer.isNotEmpty()) {
            var copied by remember { mutableStateOf(false) }
            LaunchedEffect(copied) {
                if (copied) {
                    delay(1500)
                    copied = false
                }
            }
            TextButton(onClick = { copied = actions.onCopy(answer) }, Modifier.heightIn(min = 48.dp)) { Text(if (copied) "Copié" else "Copier") }
            TextButton(onClick = { actions.onInsert(answer) }, Modifier.heightIn(min = 48.dp)) { Text("Insérer dans le message") }
        }
        if (last && (result.error != null || (entry.stopped && answer.isEmpty()))) {
            TextButton(onClick = actions.onRetry, Modifier.heightIn(min = 48.dp)) { Text("Réessayer") }
        }
    }
}

/** Brouillon + texte inséré à la suite, sans rien perdre. */
internal fun insertInDraft(draft: String, text: String): String =
    if (draft.isBlank()) text.trim() else draft.trimEnd() + "\n\n" + text.trim()
