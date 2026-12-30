package app.fwchat.ui.chat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.Selection
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.text.style.TabStopSpan
import android.util.TypedValue
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fwchat.ui.markdown.SelectionDoc
import app.fwchat.ui.markdown.SelectionDoc.Kind
import app.fwchat.ui.markdown.SelectionRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Vue de sélection plein écran: le message entier dans un seul `TextView` natif. Les poignées traversent donc tous les
 * paragraphes, et la barre de copie est celle du système.
 */
@Composable
internal fun SelectionDialog(request: SelectionRequest, onCopyAll: (String) -> Boolean, onDismiss: () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SelectionScreen(request, onCopyAll, onDismiss)
    }
}

@Composable
internal fun SelectionScreen(request: SelectionRequest, onCopyAll: (String) -> Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current.density
    val palette = remember(colors, density) {
        SelectionPalette(
            text = colors.onSurface.toArgb(), muted = colors.onSurfaceVariant.toArgb(), link = colors.primary.toArgb(),
            highlight = colors.primary.copy(alpha = 0.3f).toArgb(), code = colors.surfaceContainerHighest.toArgb(),
            quoteBar = colors.outlineVariant.toArgb(), density = density,
        )
    }
    val view = remember(context) { SelectionScrollView(context) }
    var all by remember(request) { mutableStateOf<String?>(null) }
    LaunchedEffect(view, request, palette) {
        view.text.applyPalette(palette)
        val (built, text) = withContext(Dispatchers.Default) {
            val built = request.build()
            // Pas de PrecomputedText: sur Android 15, les positions des caractères y sont fausses, donc la sélection aussi.
            built to built.doc.toSpannable(palette)
        }
        view.text.show(text, built.offset)
        all = built.doc.text
    }
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = "Fermer") }
                Text("Sélectionner", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 4.dp))
                var copied by remember { mutableStateOf(false) }
                LaunchedEffect(copied) {
                    if (copied) {
                        delay(1500)
                        copied = false
                    }
                }
                TextButton(onClick = { copied = onCopyAll(all.orEmpty()) }, enabled = !all.isNullOrEmpty()) {
                    Text(if (copied) "Copié" else "Tout copier")
                }
            }
            // Sans découpe, le texte défilé passerait par-dessus l'en-tête.
            Box(Modifier.fillMaxSize().clipToBounds()) {
                AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
                if (all == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}

internal data class SelectionPalette(
    val text: Int, val muted: Int, val link: Int, val highlight: Int, val code: Int, val quoteBar: Int, val density: Float,
)

internal class SelectionScrollView(context: Context) : ScrollView(context) {
    val text = SelectionTextView(context)

    init {
        isFillViewport = true
        clipToPadding = false
        addView(text, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

@SuppressLint("AppCompatCustomView") // pas d'AppCompat dans l'app
internal class SelectionTextView(context: Context) : TextView(context) {
    private var pending: Int? = null

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setLineSpacing(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 5f, resources.displayMetrics), 1f)
        // Découpage simple des lignes: sensiblement plus rapide sur un texte de plusieurs centaines de Ko.
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        setTextIsSelectable(true)
        // Par défaut, le texte serait recopié dans un SpannableString.
        setSpannableFactory(object : Spannable.Factory() {
            override fun newSpannable(source: CharSequence): Spannable = source as? Spannable ?: super.newSpannable(source)
        })
    }

    fun applyPalette(p: SelectionPalette) {
        val side = (16 * p.density).toInt()
        setPadding(side, side / 2, side, (48 * p.density).toInt())
        setTextColor(p.text)
        highlightColor = p.highlight
        runCatching {
            textSelectHandleLeft?.mutate()?.let { it.setTint(p.link); setTextSelectHandleLeft(it) }
            textSelectHandleRight?.mutate()?.let { it.setTint(p.link); setTextSelectHandleRight(it) }
        }
    }

    /** Affiche [content]; avec [offset], y défile et sélectionne le mot, poignées et barre de copie comprises. */
    fun show(content: Spannable, offset: Int?) {
        text = content
        pending = offset?.takeIf { it in content.indices }
        tryPending()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        tryPending()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        tryPending()
    }

    /** Les poignées et la barre de copie exigent une vue posée, dans une fenêtre active. */
    private fun tryPending() {
        if (pending == null || !hasWindowFocus()) return
        post {
            val at = pending ?: return@post
            // Tant que la hauteur est celle de l'ancien texte, l'appui viserait le mauvais endroit: on attend le prochain onLayout.
            if (layout == null || isLayoutRequested || height < layout.height) return@post
            pending = null
            requestFocus()
            val line = layout.getLineForOffset(at)
            (parent as? ScrollView)?.let { it.scrollTo(0, totalPaddingTop + layout.getLineTop(line) - it.height / 3) }
            post { pressAt(at) }
        }
    }

    /**
     * Appui long simulé sur le caractère [at]: seul moyen public d'obtenir à la fois la sélection du mot, les poignées et
     * la barre du système. Si le système ne répond pas, le mot est au moins sélectionné.
     */
    private fun pressAt(at: Int) {
        val layout = layout ?: return
        val line = layout.getLineForOffset(at)
        val left = layout.getPrimaryHorizontal(at)
        val right = if (at + 1 < layout.getLineEnd(line)) layout.getPrimaryHorizontal(at + 1) else left
        val x = (left + right) / 2 + totalPaddingLeft
        val y = (layout.getLineTop(line) + layout.getLineBaseline(line)) / 2f + totalPaddingTop
        val vibrate = isHapticFeedbackEnabled
        isHapticFeedbackEnabled = false // déjà fait dans le chat
        val now = SystemClock.uptimeMillis()
        fun touch(action: Int) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            onTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN)
        performLongClick(x, y)
        touch(MotionEvent.ACTION_UP)
        isHapticFeedbackEnabled = vibrate
        val content = text as? Spannable ?: return
        if (!hasSelection()) {
            var start = at
            var end = at + 1
            while (start > 0 && content[start - 1].isLetterOrDigit()) start--
            while (end < content.length && content[end].isLetterOrDigit()) end++
            Selection.setSelection(content, start, end)
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Mise en forme. Aucun de ces styles n'est « parcelable »: le presse-papiers ne reçoit que du texte.

internal fun SelectionDoc.toSpannable(p: SelectionPalette): Spannable {
    // Bien plus rapide que SpannableString dès qu'il y a des milliers de styles.
    val out = SpannableStringBuilder(text)
    for (s in spans) {
        val what: Any = when (s.kind) {
            Kind.BOLD -> FontSpan(bold = true)
            Kind.ITALIC -> FontSpan(italic = true)
            Kind.HEADING -> FontSpan(bold = true, scale = HEADING_SCALE[(s.level - 1).coerceIn(0, 5)])
            Kind.MONO -> FontSpan(mono = true, scale = 0.9f)
            Kind.CODE_BLOCK -> {
                out.setSpan(CodeBackground(p.code, (6 * p.density).toInt()), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                FontSpan(mono = true, scale = 0.82f)
            }
            Kind.TABLE -> {
                for (k in 1..8) out.setSpan(TabStopSpan.Standard((80 * k * p.density).toInt()), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                continue
            }
            Kind.STRIKE -> InkSpan(strike = true)
            Kind.LINK -> InkSpan(color = p.link, underline = true)
            Kind.MUTED -> InkSpan(color = p.muted)
            Kind.QUOTE -> {
                out.setSpan(QuoteBar(p.quoteBar, p.density), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                InkSpan(color = p.muted)
            }
        }
        out.setSpan(what, s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return out
}

private val HEADING_SCALE = floatArrayOf(1.4f, 1.25f, 1.12f, 1f, 1f, 0.9f)

private class FontSpan(
    private val bold: Boolean = false, private val italic: Boolean = false, private val mono: Boolean = false, private val scale: Float = 1f,
) : MetricAffectingSpan() {
    override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
    override fun updateMeasureState(paint: TextPaint) {
        val old = paint.typeface ?: Typeface.DEFAULT
        val style = old.style or (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
        paint.typeface = Typeface.create(if (mono) Typeface.MONOSPACE else old, style)
        if (scale != 1f) paint.textSize *= scale
    }
}

private class InkSpan(private val color: Int? = null, private val underline: Boolean = false, private val strike: Boolean = false) : CharacterStyle() {
    override fun updateDrawState(paint: TextPaint) {
        color?.let { paint.color = it }
        if (underline) paint.isUnderlineText = true
        if (strike) paint.isStrikeThruText = true
    }
}

private class CodeBackground(private val color: Int, private val margin: Int) : LineBackgroundSpan {
    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, line: Int,
    ) {
        val old = paint.color
        paint.color = color
        canvas.drawRect((left - margin).toFloat(), top.toFloat(), (right + margin).toFloat(), bottom.toFloat(), paint)
        paint.color = old
    }
}

private class QuoteBar(private val color: Int, private val density: Float) : LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean) = (13 * density).toInt()
    override fun drawLeadingMargin(
        c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout,
    ) {
        val old = p.color
        p.color = color
        c.drawRect(x.toFloat(), top.toFloat(), x + dir * 3 * density, bottom.toFloat(), p)
        p.color = old
    }
}
