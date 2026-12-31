package app.fwchat.ui.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
import app.fwchat.domain.ThreadItem
import app.fwchat.ui.markdown.MarkdownBlocksCache
import app.fwchat.ui.markdown.MarkdownBlocksLoader
import app.fwchat.ui.markdown.MarkdownStyle
import app.fwchat.ui.markdown.MarkdownText
import app.fwchat.ui.markdown.StreamStable
import app.fwchat.ui.markdown.StreamingMarkdown
import app.fwchat.ui.markdown.TextSelection
import app.fwchat.ui.markdown.TextSelectionArea
import app.fwchat.ui.markdown.markdownItems
import app.fwchat.ui.markdown.rememberMarkdownBlocksCache
import app.fwchat.ui.markdown.rememberMarkdownStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private fun MessageCallbacks.stopFollowingOnThinkingChange(following: MutableState<Boolean>) = MessageCallbacks(
    onCopy = onCopy, onStartEdit = onStartEdit, onCancelEdit = onCancelEdit, onSaveEdit = onSaveEdit,
    onSendEdit = onSendEdit, onRegenerate = onRegenerate, onRetry = onRetry, onFork = onFork, onDelete = onDelete,
    onSibling = onSibling,
    onThinkingToggle = { id, m -> following.value = false; onThinkingToggle(id, m) },
    onThinkingShowAll = { id, m -> following.value = false; onThinkingShowAll(id, m) },
    onThinkingShrink = { id, m -> following.value = false; onThinkingShrink(id, m) },
    onOpenSettings = onOpenSettings, onOpenModels = onOpenModels, onOpenParams = onOpenParams,
    onOpenImage = onOpenImage, onOpenCompaction = onOpenCompaction,
)

/** Actions déclenchées depuis les messages (créées une seule fois par écran: instance stable). */
@Stable
class MessageCallbacks(
    val onCopy: (String) -> Unit,
    val onStartEdit: (String) -> Unit,
    val onCancelEdit: () -> Unit,
    val onSaveEdit: (messageId: String, text: String, images: List<String>) -> Unit,
    val onSendEdit: (messageId: String, text: String, images: List<String>) -> Unit,
    val onRegenerate: (String) -> Unit,
    /** « Réessayer » sur une erreur (supprime l'erreur vide précédente une fois la nouvelle génération terminée). */
    val onRetry: (String) -> Unit,
    val onFork: (String) -> Unit,
    val onDelete: (String) -> Unit,
    val onSibling: (ThreadItem, Int) -> Unit,
    val onThinkingToggle: (String, ThinkingMode) -> Unit,
    val onThinkingShowAll: (String, ThinkingMode) -> Unit,
    val onThinkingShrink: (String, ThinkingMode) -> Unit,
    /** Erreur « clé API invalide »: ouvre les Réglages. */
    val onOpenSettings: () -> Unit = {},
    /** Erreur « modèle introuvable »: ouvre le sélecteur de modèle. */
    val onOpenModels: () -> Unit = {},
    /** Réponse tronquée / coupée pendant la réflexion: ouvre les paramètres de génération du chat. */
    val onOpenParams: () -> Unit = {},
    /** Image en plein écran: toutes celles du message, et celle à montrer d'abord. */
    val onOpenImage: (images: List<String>, index: Int) -> Unit = { _, _ -> },
    /** Séparateur « Conversation compactée »: lire le résumé. */
    val onOpenCompaction: () -> Unit = {},
)

private data class FollowSignal(
    val total: Int,
    val lastIndex: Int,
    val lastEnd: Int,
    val viewport: Int,
    val canScrollForward: Boolean,
    val paused: Boolean,
)

/**
 * Descend tout en bas, même si le dernier élément est plus haut que l'écran.
 * Tolère l'interruption par un geste de l'utilisateur (la coroutine appelante n'est pas annulée pour autant).
 */
internal suspend fun LazyListState.scrollToBottom() {
    try {
        val total = layoutInfo.totalItemsCount
        if (total == 0) return
        if (layoutInfo.visibleItemsInfo.lastOrNull()?.index != total - 1) scrollToItem(total - 1)
        var guard = 0
        while (canScrollForward && guard++ < 3) scrollBy(SCROLL_TO_END_PX)
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
    }
}

private const val SCROLL_TO_END_PX = 1_000_000f

/** Réponse terminée de cette taille ou moins: UN item (Column de blocs), parsé à la composition (visible seulement). */
internal const val SMALL_MESSAGE_CHARS = 4_000

/** Texte brut affiché à la place d'un gros message le temps de son parse hors thread principal. */
private const val PLACEHOLDER_CHARS = 1_200

/** Parseur + partie stable d'un message en cours de génération (voir [LiveMarkdowns]). */
@Stable
internal class LiveEntry(
    val id: String,
    /** Texte à utiliser si le moteur n'a pas (encore) de texte live pour ce message. */
    val fallback: String,
    val markdown: StreamingMarkdown,
    val stable: State<StreamStable>,
)

/**
 * Un [StreamingMarkdown] par message en cours de génération. Le parseur incrémental vient du cache LRU
 * (`cache.incremental(id)`): à la fin du flux, le rendu final le reprend et ne re-parse que la fin du message.
 */
@Stable
internal class LiveMarkdowns(
    private val cache: MarkdownBlocksCache,
    private val streaming: State<Map<String, StreamingText>>,
) {
    private val entries = HashMap<String, LiveEntry>()
    private val seen = HashSet<String>()

    /** Écrit sous nos yeux: garde ses items par bloc une fois fini, donc une sélection en cours. */
    fun wasLive(id: String): Boolean = id in seen

    fun entry(m: Message): LiveEntry = entries.getOrPut(m.id) {
        val id = m.id
        seen += id
        val fallback = m.content
        val md = StreamingMarkdown(cache.incremental(id, streaming = true))
        LiveEntry(id, fallback, md, md.stableState { streaming.value[id]?.content ?: fallback })
    }

    /** Oublie les messages qui ne sont plus en cours de génération. */
    fun retain(liveIds: Set<String>) {
        if (entries.keys.any { it !in liveIds }) entries.keys.retainAll(liveIds)
    }
}

/**
 * Liste des messages du chemin actif.
 *
 * Performance (très gros textes):
 * - le lambda de la LazyColumn ne lit JAMAIS [streaming] directement: seuls les items du message en cours le lisent;
 * - un message en cours émet en items `markdownItems` ses seuls blocs FERMÉS ([LiveMarkdowns]; l'état lu ne change
 *   que quand un bloc se ferme), le dernier bloc ouvert est rendu dans UN item « vivant » ([LiveBody]) — un token
 *   ne recompose donc que cet item, jamais les centaines de blocs déjà finis;
 * - les gros messages terminés sont parsés hors thread principal ([MarkdownBlocksLoader], texte brut en attendant),
 *   les petits à la composition de leur item (donc seulement s'ils sont visibles);
 * - un message utilisateur très long est replié ([LongText]).
 *
 * Suivi du bas ([following]): tant qu'il est vrai, la vue colle au bas même quand le message en cours grandit.
 * Un geste de défilement vers le haut le désactive; il se réactive quand l'utilisateur revient en bas.
 *
 * Sélection ([selection]): une seule zone pour toute la liste. Tant que du texte est sélectionné, le suivi du bas attend et
 * le message en cours reste affiché tel quel (un texte qui change perdrait sa sélection); il se rattrape ensuite.
 */
@Composable
internal fun MessageList(
    ui: ChatUiState,
    streaming: State<Map<String, StreamingText>>,
    callbacks: MessageCallbacks,
    listState: LazyListState,
    following: MutableState<Boolean>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    selection: TextSelection = remember { TextSelection() },
) {
    @Suppress("NAME_SHADOWING")
    val streaming = remember(streaming, selection) { streaming.heldWhile { selection.active } }
    // Déplier / replier la réflexion est un geste de lecture: le bloc doit grandir VERS LE BAS à sa place. Si le suivi
    // du bas restait actif, il recollerait la vue au bas de la liste et le bloc semblerait s'étirer vers le haut.
    @Suppress("NAME_SHADOWING")
    val callbacks = remember(callbacks, following) { callbacks.stopFollowingOnThinkingChange(following) }
    val style = rememberMarkdownStyle()
    val thinkStyle = rememberThinkingStyle(style)
    val cache = rememberMarkdownBlocksCache()
    val scope = rememberCoroutineScope()
    val loader = remember(cache, scope) { MarkdownBlocksLoader(cache, scope) }
    val live = remember(cache, streaming) { LiveMarkdowns(cache, streaming) }
    // Messages utilisateur longs dépliés (état d'affichage local, lu par le lambda de la LazyColumn).
    val expanded = remember { mutableStateListOf<String>() }

    val connection = rememberFollowBottom(listState, following) { selection.active }

    TextSelectionArea(selection, modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.nestedScroll(connection),
            contentPadding = contentPadding,
        ) {
            // Parse des gros messages terminés: demandé du plus récent au plus ancien (le bas de l'écran d'abord).
            for (k in ui.thread.indices.reversed()) {
                val m = ui.thread[k].message
                if (m.role == Role.ASSISTANT && !m.isLive() && m.content.length > SMALL_MESSAGE_CHARS && ui.editingMessageId != m.id) {
                    loader.blocks(m.id, m.content)
                }
            }
            val liveIds = HashSet<String>()
            ui.thread.forEachIndexed { index, ti ->
                val m = ti.message
                when (m.role) {
                    Role.USER -> userItems(ti, ui, callbacks, style, expanded)
                    Role.ASSISTANT -> {
                        if (m.isLive() && ui.editingMessageId != m.id) liveIds.add(m.id)
                        assistantItems(ti, ui, streaming, callbacks, style, thinkStyle, loader, live)
                    }
                }
                ui.compaction?.takeIf { it.anchorIndex == index }?.let { c ->
                    plainItem(key = "compaction:${c.compaction.id}", contentType = "compaction") {
                        CompactionDivider(index + 1, c.stale, callbacks.onOpenCompaction)
                    }
                }
            }
            live.retain(liveIds)
        }
    }
}

/** Item sans texte à sélectionner: boutons, images, champs. */
private fun LazyListScope.plainItem(key: String, contentType: String, content: @Composable LazyItemScope.() -> Unit) =
    item(key = key, contentType = contentType) { DisableSelection { content() } }

/** Dernière valeur lue avant que [held] devienne vrai, puis de nouveau la valeur courante. */
private fun <T : Any> State<T>.heldWhile(held: () -> Boolean): State<T> {
    var last: T? = null
    return derivedStateOf { last?.takeIf { held() } ?: value.also { last = it } }
}

/**
 * Suivi du bas de [listState] tant que [following] est vrai (voir [MessageList]) et que [paused] est faux. La connexion est à
 * poser sur la liste.
 */
@Composable
internal fun rememberFollowBottom(
    listState: LazyListState,
    following: MutableState<Boolean>,
    paused: () -> Boolean = { false },
): NestedScrollConnection {
    val connection = remember(following, listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Doigt qui descend = le contenu remonte vers le début: l'utilisateur lit plus haut.
                if (source == NestedScrollSource.UserInput && available.y > 0f && listState.canScrollBackward) {
                    following.value = false
                }
                return Offset.Zero
            }
        }
    }

    // Suivi du bas: réagit à toute variation de la mise en page (texte qui grandit, clavier, nouveaux messages).
    LaunchedEffect(listState, following) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            FollowSignal(
                total = info.totalItemsCount,
                lastIndex = last?.index ?: -1,
                lastEnd = (last?.offset ?: 0) + (last?.size ?: 0),
                viewport = info.viewportEndOffset - info.viewportStartOffset,
                canScrollForward = listState.canScrollForward,
                paused = paused(),
            )
        }.collect { s ->
            if (s.paused) return@collect
            if (following.value && s.total > 0 && s.canScrollForward) listState.scrollToBottom()
        }
    }

    // Sélection étirée vers le haut: la liste a défilé sans le doigt dessus. La lecture reste là où elle est.
    LaunchedEffect(listState, following) {
        var from: Pair<Int, Int>? = null
        snapshotFlow { paused() }.collect { selecting ->
            val at = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            val start = from
            if (start != null && listState.canScrollForward && compareValuesBy(at, start, { it.first }, { it.second }) < 0) following.value = false
            from = at.takeIf { selecting }
        }
    }

    // Retour en bas par le geste: le suivi reprend.
    LaunchedEffect(listState, following) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && !listState.canScrollForward) following.value = true
        }
    }
    return connection
}

private fun LazyListScope.userItems(
    ti: ThreadItem,
    ui: ChatUiState,
    cb: MessageCallbacks,
    style: MarkdownStyle,
    expanded: SnapshotStateList<String>,
) {
    val m = ti.message
    if (ui.editingMessageId == m.id) {
        plainItem(key = "m:${m.id}:edit", contentType = "edit") {
            EditBox(message = m, isUser = true, generating = ui.generating, cb = cb)
        }
        return
    }
    if (m.images.isNotEmpty()) {
        plainItem(key = "m:${m.id}:images", contentType = "images") {
            MessageImages(m.images) { cb.onOpenImage(m.images, it) }
        }
    }
    if (m.content.isBlank() && m.images.isNotEmpty()) {
        // Images seules: pas de bulle vide.
    } else if (!LongText.isLong(m.content)) {
        item(key = "m:${m.id}:user", contentType = "user") {
            UserBubble(m.content, style)
        }
    } else if (m.id !in expanded) {
        item(key = "m:${m.id}:user", contentType = "user-long") {
            LongUserPreview(m.content, style) { expanded.add(m.id) }
        }
    } else {
        // Texte complet: tranches paresseuses (une bulle découpée en items), jamais un seul Text géant.
        val chunks = LongText.chunks(m.content)
        for (c in chunks.indices) {
            item(key = "m:${m.id}:user:$c", contentType = "user-chunk") {
                LongUserChunk(
                    text = chunks[c].removeSuffix("\n"),
                    first = c == 0,
                    last = c == chunks.lastIndex,
                    style = style, separator = if (c == 0) "\n\n" else if (chunks[c - 1].endsWith('\n')) "\n" else "",
                    onCollapse = { expanded.remove(m.id) },
                )
            }
        }
    }
    plainItem(key = "m:${m.id}:actions", contentType = "actions") {
        ActionsBar(ti, assistant = false, generating = ui.generating, cb = cb)
    }
}

private fun LazyListScope.assistantItems(
    ti: ThreadItem,
    ui: ChatUiState,
    streaming: State<Map<String, StreamingText>>,
    cb: MessageCallbacks,
    style: MarkdownStyle,
    thinkStyle: MarkdownStyle,
    loader: MarkdownBlocksLoader,
    liveMarkdowns: LiveMarkdowns,
) {
    val m = ti.message
    val live = m.status == MessageStatus.STREAMING
    val editing = ui.editingMessageId == m.id
    val override = ui.thinkingOverrides[m.id]

    // Repère pour les lecteurs d'écran: qui parle (1 dp, ne change pas la mise en page).
    item(key = "m:${m.id}:who", contentType = "who") { SpeakerMarker("Assistant") }

    // 1. Bloc de réflexion. En direct, le mode dépend du contenu (lu dans l'item): aperçu tant que la réponse n'a
    // pas commencé, replié dès le premier token. Terminé: replié sauf choix explicite.
    if (live) {
        item(key = "m:${m.id}:think", contentType = "think") {
            LiveThinking(m, streaming, override, cb, thinkStyle)
        }
    } else if (!m.reasoning.isNullOrBlank()) {
        val mode = ThinkingStates.resolve(override, messageStreaming = false, hasContent = m.content.isNotEmpty())
        thinkingItems(m, m.reasoning, mode, cb, thinkStyle, loader)
    }

    // 2. Corps de la réponse
    if (editing) {
        plainItem(key = "m:${m.id}:edit", contentType = "edit") {
            EditBox(message = m, isUser = false, generating = ui.generating, cb = cb)
        }
        return
    }
    if (live) {
        val entry = liveMarkdowns.entry(m)
        // Lecture d'état: ce lambda ne se ré-exécute que lorsqu'un bloc se ferme (pas à chaque token).
        val stable = entry.stable.value
        markdownItems(
            key = "m:${m.id}:b",
            blocks = stable.blocks,
            style = style,
            modifier = Modifier.padding(horizontal = 16.dp),
            lastBlockSlices = stable.lastBlockSlices,
        )
        item(key = "m:${m.id}:live", contentType = "live") {
            LiveBody(entry, streaming, style)
        }
        return
    }
    if (m.content.isNotEmpty()) {
        markdownBody(
            key = "m:${m.id}:b",
            cacheKey = m.id,
            text = m.content,
            style = style,
            modifier = Modifier.padding(horizontal = 16.dp),
            loader = loader,
            wasLive = liveMarkdowns.wasLive(m.id),
        )
    }

    // 3. Pied: erreur / interruption / méta + actions
    plainItem(key = "m:${m.id}:foot", contentType = "foot") {
        AssistantFooter(ti, ui.generating, cb)
    }
}

/**
 * Texte markdown terminé dans la LazyColumn. Petit: un seul item, parsé à sa composition. Gros: un item par bloc
 * (laziness), blocs parsés hors thread principal ([loader]); texte brut tronqué en attendant.
 */
internal fun LazyListScope.markdownBody(
    key: String,
    cacheKey: Any,
    text: String,
    style: MarkdownStyle,
    modifier: Modifier,
    loader: MarkdownBlocksLoader,
    wasLive: Boolean = false,
) {
    val small = text.length <= SMALL_MESSAGE_CHARS
    val blocks = if (!small) loader.blocks(cacheKey, text) else if (wasLive) loader.ready(cacheKey, text) else null
    if (small && blocks == null) {
        item(key = key, contentType = "md:msg") {
            MarkdownText(
                text = text,
                style = style,
                selectable = true,
                resetKey = cacheKey,
                modifier = modifier.padding(bottom = style.blockSpacing),
            )
        }
        return
    }
    if (blocks != null) {
        markdownItems(key = key, blocks = blocks, style = style, modifier = modifier)
    } else {
        plainItem(key = "$key:wait", contentType = "md:wait") {
            Text(
                text = text.take(PLACEHOLDER_CHARS) + "…",
                style = style.body,
                maxLines = 14,
                overflow = TextOverflow.Clip,
                modifier = modifier.padding(bottom = style.blockSpacing),
            )
        }
    }
}

@Composable
private fun rememberThinkingStyle(base: MarkdownStyle): MarkdownStyle {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    return remember(base, color) {
        fun TextStyle.dim() = copy(
            fontSize = (fontSize.value - 2f).coerceAtLeast(12f).sp,
            lineHeight = (lineHeight.value - 3f).coerceAtLeast(16f).sp,
            color = color,
        )
        base.copy(
            body = base.body.dim(),
            headings = base.headings.map { it.dim() },
            table = base.table.dim(),
            code = base.code.copy(color = color),
        )
    }
}

internal fun Message.isLive(): Boolean = status == MessageStatus.STREAMING

@Composable
internal fun rememberLiveText(
    id: String,
    streaming: State<Map<String, StreamingText>>,
): State<StreamingText?> = remember(id, streaming) { derivedStateOf { streaming.value[id] } }
