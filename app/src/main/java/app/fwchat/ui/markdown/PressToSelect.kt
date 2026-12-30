package app.fwchat.ui.markdown

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

/** Ouvre la vue de sélection. null = appui long sans effet. */
val LocalSelectText = compositionLocalOf<((SelectionRequest) -> Unit)?> { null }

private val LocalPressArea = compositionLocalOf<PressArea?> { null }

/** Textes affichés dans une zone, pour retrouver le caractère sous le doigt. */
private class PressArea {
    class Leaf {
        var coordinates: LayoutCoordinates? = null
        var layout: TextLayoutResult? = null
        lateinit var position: (Int) -> SelectionPosition
    }

    val leaves = LinkedHashSet<Leaf>()
    var coordinates: LayoutCoordinates? = null

    /** Le texte pressé, ou le plus proche (marge, puce, espace entre deux paragraphes). */
    fun positionAt(window: Offset): SelectionPosition? {
        var best: SelectionPosition? = null
        var bestDistance = Float.MAX_VALUE
        for (leaf in leaves) {
            val c = leaf.coordinates?.takeIf { it.isAttached } ?: continue
            val layout = leaf.layout ?: continue
            val p = c.windowToLocal(window)
            val dy = maxOf(0f, -p.y, p.y - c.size.height)
            val dx = maxOf(0f, -p.x, p.x - c.size.width)
            val distance = dy * 4 + dx // d'abord la bonne ligne
            if (distance < bestDistance) {
                bestDistance = distance
                best = leaf.position(layout.getOffsetForPosition(p))
            }
        }
        return best
    }
}

/**
 * Zone dont l'appui long ouvre le message entier dans la vue de sélection, à l'endroit pressé. Les liens, boutons et le
 * défilement gardent leurs gestes: rien n'est consommé avant la fin de l'appui long.
 */
@Composable
fun SelectableArea(source: () -> SelectionRequest, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val open = LocalSelectText.current
    if (open == null) {
        Box(modifier, propagateMinConstraints = true) { content() }
        return
    }
    val area = remember { PressArea() }
    val haptics = LocalHapticFeedback.current
    val currentSource = rememberUpdatedState(source)
    val currentOpen = rememberUpdatedState(open)
    Box(
        modifier.onPlaced { area.coordinates = it }.pointerInput(area) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // En coordonnées de la fenêtre: le texte peut bouger sous le doigt pendant une réponse.
                val start = area.coordinates?.takeIf { it.isAttached }?.localToWindow(down.position) ?: return@awaitEachGesture
                val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.singleOrNull()?.takeIf { it.id == down.id && it.pressed } ?: break
                        val now = area.coordinates?.takeIf { it.isAttached }?.localToWindow(change.position) ?: break
                        if ((now - start).getDistance() > viewConfiguration.touchSlop) break
                    }
                    true
                }
                if (ended != null) return@awaitEachGesture
                val position = area.positionAt(start) ?: return@awaitEachGesture
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                currentOpen.value(currentSource.value().at(position))
                // Le lien ou le bouton sous le doigt ne doit pas réagir au relâchement.
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        },
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalPressArea provides area) {
            CompositionLocalProvider(LocalOpenAt provides { p -> currentOpen.value(currentSource.value().at(p)) }) { content() }
        }
    }
}

private val LocalOpenAt = compositionLocalOf<((SelectionPosition) -> Unit)?> { null }

/** `Text` d'une [SelectableArea]. [position] traduit une position dans [text] en position dans le message. */
@Composable
internal fun PressableText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
    position: (Int) -> SelectionPosition,
) {
    val area = LocalPressArea.current
    val open = LocalOpenAt.current
    if (area == null || open == null) {
        Text(text, modifier, style = style, softWrap = softWrap, maxLines = maxLines, overflow = overflow, textAlign = textAlign)
        return
    }
    val leaf = remember(area) { PressArea.Leaf().also { it.position = position } }
    SideEffect { leaf.position = position }
    DisposableEffect(area, leaf) {
        area.leaves += leaf
        onDispose { area.leaves -= leaf }
    }
    Text(
        text,
        modifier.onPlaced { leaf.coordinates = it }.semantics {
            customActions = listOf(CustomAccessibilityAction("Sélectionner le texte") { open(leaf.position(0)); true })
        },
        style = style, softWrap = softWrap, maxLines = maxLines, overflow = overflow, textAlign = textAlign,
        onTextLayout = { leaf.layout = it },
    )
}
