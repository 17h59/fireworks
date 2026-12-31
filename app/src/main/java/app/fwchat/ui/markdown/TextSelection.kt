package app.fwchat.ui.markdown

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuComponent
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// ----------------------------------------------------------------------------------------------
// Sélection de texte à même la conversation (voir docs/MARKDOWN_API.md).
// ----------------------------------------------------------------------------------------------

/** Ouvre la vue de sélection plein écran (menu d'un message). null = pas d'entrée dans le menu. */
val LocalSelectText = compositionLocalOf<((SelectionRequest) -> Unit)?> { null }

private val LocalTextSelection = staticCompositionLocalOf<TextSelection?> { null }
private val LocalSelectionScope = staticCompositionLocalOf<CoroutineScope?> { null }

/** La sélection d'une [TextSelectionArea]. Une instance par zone. */
@Stable
class TextSelection {
    internal var state by mutableStateOf(SelectionState())
        private set

    /** Du texte est sélectionné. */
    val active: Boolean by derivedStateOf { state.selectedTexts.any { it.isNotEmpty() } }

    private val shown = LinkedHashSet<SelectableLeaf>()

    fun clear() = state.clear()

    /** La zone disparaît: son état Compose garderait sinon les textes d'une sélection qui n'existe plus. */
    internal fun detach() {
        state = SelectionState()
    }

    internal fun enter(leaf: SelectableLeaf) {
        shown += leaf
    }

    /**
     * Compose retient les textes sélectionnés même hors de l'écran: si l'un d'eux part quand même, c'est qu'il n'existe plus
     * (message supprimé, réflexion repliée…).
     */
    internal fun leave(leaf: SelectableLeaf, scope: CoroutineScope) {
        shown -= leaf
        if (!active) return
        val id = leaf.id.toString()
        // Pas ici même: on est en train d'appliquer une composition.
        if (state.selectedTexts.any { it.leaf() == id }) scope.launch { clear() }
    }

    /** Le texte sélectionné tel qu'on le lit: paragraphes séparés, puces, tableaux en colonnes. */
    internal fun readable(): String = readable(state.selectedTexts)

    internal var coordinates: LayoutCoordinates? = null

    /**
     * Compose ne sélectionne que si le doigt est sur le texte lui-même, or un lien le recouvre et une ligne courte laisse du
     * vide à côté. Renvoie le caractère visé dans ces deux cas; null si Compose s'en occupe ou s'il n'y a rien à cette hauteur.
     */
    internal fun missedAt(root: Offset): Pair<SelectableLeaf, Int>? {
        var best: Pair<SelectableLeaf, Int>? = null
        var bestDistance = Float.MAX_VALUE
        for (leaf in shown) {
            val c = leaf.coordinates?.takeIf { it.isAttached } ?: continue
            val layout = leaf.layout ?: continue
            val p = c.localPositionOf(c.findRootCoordinates(), root)
            if (p.y < 0 || p.y > c.size.height) continue
            val distance = maxOf(0f, -p.x, p.x - c.size.width)
            if (distance < bestDistance) {
                bestDistance = distance
                best = leaf to layout.getOffsetForPosition(p)
            }
        }
        val (leaf, at) = best ?: return null
        val text = leaf.layout!!.layoutInput.text
        if (text.isEmpty()) return null
        return best.takeIf { bestDistance > 0 || text.hasLinkAnnotations(maxOf(0, at - 1), minOf(text.length, at + 1)) }
    }

    /** Sélectionne le mot à [at] dans [leaf]. */
    internal fun selectWord(leaf: SelectableLeaf, at: Int) {
        val text = leaf.layout?.layoutInput?.text ?: return
        // Presser le vide ou une espace vise le mot d'avant.
        var on = at.coerceAtMost(text.length - 1)
        while (on > 0 && text[on].isWhitespace()) on--
        val word = leaf.layout!!.getWordBoundary(on)
        var before = 0
        for (t in state.getSelectableTexts()) {
            if (t.leaf() == leaf.id.toString()) {
                if (word.start > 0) {
                    state.select(TextRange(before + word.start, before + word.end))
                } else if (text.length > 1) {
                    // `select` placerait le début d'un texte à la FIN du précédent. À l'envers depuis le 2e caractère, puis
                    // étendu d'un mot, il tombe au bon endroit.
                    state.select(TextRange(before + maxOf(word.end, 2), before + 1))
                    state.extendSelectionByWord()
                }
                return
            }
            before += t.length
        }
    }

    companion object {
        internal fun readable(texts: List<AnnotatedString>): String = buildString {
            for (t in texts) {
                if (t.isEmpty()) continue
                fun mark(tag: String) = t.getStringAnnotations(tag, 0, t.length).firstOrNull()?.item
                if (isNotEmpty()) append(mark(SEPARATOR) ?: "\n\n")
                mark(LEAD)?.let(::append)
                append(if (mark(CELL) != null) t.text.replace('\n', ' ') else t.text)
            }
        }
    }
}

/**
 * Texte sélectionnable par appui long, d'un seul tenant sur tout [content], listes paresseuses comprises: poignées, barre
 * système, défilement au bord et éléments retenus hors écran viennent du `SelectionContainer` de Compose. Retour l'efface.
 * Tout `Text` de [content] devient sélectionnable: envelopper le reste (boutons, libellés) dans `DisableSelection`.
 */
@Composable
fun TextSelectionArea(selection: TextSelection, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val system = LocalClipboard.current
    val readable = remember(system, selection) { ReadableClipboard(system, selection) }
    val scope = rememberCoroutineScope()
    DisposableEffect(selection) { onDispose { selection.detach() } }
    BackHandler(enabled = selection.active) { selection.clear() }
    val haptics = LocalHapticFeedback.current
    CompositionLocalProvider(LocalClipboard provides readable) {
        SelectionContainer(
            selection.state,
            // « Tout sélectionner » ne prendrait que ce qui est composé: trompeur dans une liste paresseuse.
            modifier.onPlaced { selection.coordinates = it }.pointerInput(selection) { completeLongPress(selection, haptics) }
                .filterTextContextMenuComponents(withoutSelectAll),
        ) {
            CompositionLocalProvider(LocalClipboard provides system, LocalTextSelection provides selection, LocalSelectionScope provides scope, content = content)
        }
    }
}

private val withoutSelectAll = { c: TextContextMenuComponent -> c.key != TextContextMenuKeys.SelectAllKey }

/** Appui long sur un lien ou à côté d'une ligne courte: voir [TextSelection.missedAt]. */
private suspend fun PointerInputScope.completeLongPress(selection: TextSelection, haptics: HapticFeedback) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (down.type == PointerType.Mouse) return@awaitEachGesture
    val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Final)
            val change = event.changes.singleOrNull()?.takeIf { it.id == down.id && it.pressed } ?: break
            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
        }
    }
    if (released != null) return@awaitEachGesture
    val area = selection.coordinates?.takeIf { it.isAttached } ?: return@awaitEachGesture
    val (leaf, at) = selection.missedAt(area.localToRoot(down.position)) ?: return@awaitEachGesture
    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    selection.selectWord(leaf, at)
    // Le relâchement ne doit ni ouvrir le lien ni effacer la sélection.
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
    // Compose vient de l'effacer: il prend ce relâchement pour une simple touche.
    awaitPointerEvent(PointerEventPass.Final)
    if (!selection.active) selection.selectWord(leaf, at)
}

/** À poser sur l'écran: toucher hors de la zone efface la sélection (dedans, Compose s'en charge). */
fun Modifier.clearsSelectionOutside(selection: TextSelection): Modifier = pointerInput(selection) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!selection.active) return@awaitEachGesture
        val area = selection.coordinates?.takeIf { it.isAttached }?.boundsInRoot() ?: return@awaitEachGesture
        if (!area.contains(down.position)) selection.clear()
    }
}

/** Remplace le texte brut recollé par Compose par sa version lisible. */
private class ReadableClipboard(private val system: Clipboard, private val selection: TextSelection) : Clipboard by system {
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val text = selection.readable()
        val entry = if (clipEntry == null || text.isEmpty()) clipEntry else ClipEntry(ClipData.newPlainText("message", text))
        runCatching { system.setClipEntry(entry) } // texte trop gros pour le presse-papiers: ne pas planter
    }
}

// ------------------------------------------------------------------ textes

private const val SEPARATOR = "copy.separator"
private const val LEAD = "copy.lead"
private const val CELL = "copy.cell"
private const val LEAF = "copy.leaf"

private fun AnnotatedString.leaf(): String? = getStringAnnotations(LEAF, 0, length).firstOrNull()?.item

/** Place d'un texte affiché dans le texte copié. */
@Immutable
internal data class CopyAs(
    /** Entre le texte précédent et celui-ci. */
    val separator: String = "\n\n",
    /** Devant le texte, si son début est sélectionné: la puce, qui n'est pas du texte à l'écran. */
    val lead: String = "",
    val indent: String = "",
    val cell: Boolean = false,
) {
    /** Bloc [index] de [blocks]; le premier prend la place du groupe. */
    fun block(blocks: List<MdBlock>, index: Int, gap: String = "\n\n"): CopyAs = when {
        index == 0 -> this
        blocks[index - 1] === MdRule -> CopyAs("$gap———$gap$indent", "", indent)
        else -> CopyAs(gap + indent, "", indent)
    }

    fun item(list: MdList, index: Int, depth: Int): CopyAs {
        val marker = listMarker(list, index, depth)
        val inner = indent + " ".repeat(marker.length)
        return if (index == 0) CopyAs(separator, lead + marker, inner)
        else CopyAs((if (list.tight) "\n" else "\n\n") + indent, marker, inner)
    }

    /** Code et formules: à la ligne, jamais décalés par une puce. */
    fun raw(): CopyAs = CopyAs(if (lead.isEmpty()) separator.removeSuffix(indent) else separator, if (lead.isEmpty()) "" else lead.trimEnd() + "\n")

    /** Cellule [column] d'une rangée; [skipped] cellules vides juste avant elle. */
    fun cell(firstRow: Boolean, column: Int, skipped: Int): CopyAs {
        val start = column == skipped
        val tabs = "\t".repeat(if (start) skipped else skipped + 1)
        return CopyAs((if (!start) "" else if (firstRow) raw().separator else "\n") + tabs, if (start && firstRow) raw().lead else "", cell = true)
    }
}

internal fun listMarker(list: MdList, index: Int, depth: Int): String = when {
    list.items[index].checked == true -> "☑ "
    list.items[index].checked == false -> "☐ "
    list.ordered -> "${list.start + index}. "
    else -> BULLETS[depth % BULLETS.size] + " "
}

internal class SelectableLeaf {
    val id = nextId++
    var coordinates: LayoutCoordinates? = null
    var layout: TextLayoutResult? = null

    private companion object {
        var nextId = 0 // thread principal
    }
}

/** `Text` d'un message. Dans une [TextSelectionArea], [copy] dit comment il se recolle aux autres dans le presse-papiers. */
@Composable
internal fun SelectableText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
    copy: CopyAs = CopyAs(),
) {
    val selection = LocalTextSelection.current
    if (selection == null) {
        Text(text, modifier, style = style, softWrap = softWrap, maxLines = maxLines, overflow = overflow, textAlign = textAlign)
        return
    }
    val leaf = remember(selection) { SelectableLeaf() }
    val scope = LocalSelectionScope.current
    DisposableEffect(selection, leaf) {
        selection.enter(leaf)
        onDispose { if (scope != null) selection.leave(leaf, scope) }
    }
    val marked = remember(text, copy, leaf) { text.marked(copy, leaf.id) }
    Text(
        marked, modifier.onPlaced { leaf.coordinates = it }, style = style, softWrap = softWrap, maxLines = maxLines,
        overflow = overflow, textAlign = textAlign, onTextLayout = { leaf.layout = it },
    )
}

private fun AnnotatedString.marked(copy: CopyAs, id: Int): AnnotatedString {
    if (isEmpty()) return this
    return AnnotatedString.Builder(this).apply {
        addStringAnnotation(LEAF, id.toString(), 0, length)
        addStringAnnotation(SEPARATOR, copy.separator, 0, length)
        // Un morceau pris au milieu perd l'annotation du premier caractère, donc sa puce.
        if (copy.lead.isNotEmpty()) addStringAnnotation(LEAD, copy.lead, 0, 1)
        if (copy.cell) addStringAnnotation(CELL, "", 0, length)
    }.toAnnotatedString()
}

/** Contenu sélectionnable ou non, selon [selectable]. */
@Composable
internal fun SelectableIf(selectable: Boolean, content: @Composable () -> Unit) {
    if (selectable) content() else DisableSelection { CompositionLocalProvider(LocalTextSelection provides null, content = content) }
}
