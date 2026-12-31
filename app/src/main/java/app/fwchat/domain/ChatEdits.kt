package app.fwchat.domain

import androidx.compose.runtime.Immutable
import java.text.Normalizer

/**
 * Modifications faites par `/btw` dans des messages déjà écrits. Une demande = un lot, appliqué d'un coup et annulable
 * plus tard, en entier ou message par message.
 */
@Immutable
data class EditBatch(
    val id: String,
    val chatId: String,
    /** Demande de l'utilisateur. */
    val request: String,
    val createdAt: Long,
    /** L'IA n'a peut-être pas tout revu (limite atteinte). */
    val partial: Boolean,
    val edits: List<MessageEdit>,
) {
    val messages: Int get() = edits.count { !it.summary }
    val undone: Boolean get() = edits.none { it.state == EditState.ACTIVE || it.state == EditState.CHANGED }
}

enum class EditState {
    ACTIVE,
    /** Le texte a encore changé depuis: annuler écraserait ce changement. */
    CHANGED,
    REVERTED,
    /** Résumé supprimé ou refait depuis: plus rien à annuler. */
    GONE,
}

@Immutable
data class MessageEdit(
    val id: String,
    /** Message, ou compactage si [summary]. */
    val targetId: String,
    val summary: Boolean,
    val before: String,
    val after: String,
    val state: EditState,
)

/** Texte à remplacer. Ignoré si le texte actuel n'est plus [before]. */
data class PlannedEdit(val targetId: String, val summary: Boolean, val before: String, val after: String)

/** [skipped] = textes modifiés ou supprimés entre-temps, laissés tels quels. */
data class AppliedEdits(val batch: EditBatch?, val skipped: Int)

/** [conflicts] = modifications non annulées: le texte a changé depuis. */
data class UndoResult(val restored: Int, val conflicts: List<String>)

/** Résultat des modifications d'une réponse `/btw`. */
@Immutable
data class AsideEdits(
    /** null = rien n'a pu être modifié. */
    val batchId: String?,
    val messages: Int,
    val summary: Boolean = false,
    /** Textes changés ou supprimés pendant la réponse, laissés tels quels. */
    val skipped: Int = 0,
    val partial: Boolean = false,
)

/** Recherche tolérante: les modèles recopient rarement les apostrophes, guillemets et espaces typographiques à l'identique. */
object LooseText {
    /** Texte simplifié, avec pour chaque caractère sa position d'origine (et la fin en dernier). */
    class Folded(val text: String, val at: IntArray)

    /** [fuzzy] = ignore aussi la casse et les accents (recherche de mots). */
    fun fold(source: String, fuzzy: Boolean = false): Folded {
        val out = StringBuilder(source.length)
        val at = ArrayList<Int>(source.length + 1)
        fun put(c: Char, i: Int) { out.append(c); at += i }
        source.forEachIndexed { i, c ->
            when {
                c == '\'' || c == '’' || c == '‘' || c == 'ʼ' -> put('\'', i)
                c == '"' || c == '“' || c == '”' || c == '«' || c == '»' || c == '„' -> {
                    // « mot » et "mot" sont équivalents: l'espace intérieur ne compte pas.
                    if (c == '»' && out.isNotEmpty() && out.last() == ' ') { out.setLength(out.length - 1); at.removeAt(at.lastIndex) }
                    put('"', i)
                }
                c.isSpace() ->
                    if (out.isNotEmpty() && out.last() != ' ' && !(source.previousSolid(i) == '«')) put(' ', i)
                c == '–' || c == '—' || c == '‑' || c == '−' -> put('-', i)
                c == '…' -> repeat(3) { put('.', i) }
                c == '\u200B' || c == '\uFEFF' || c == '\u00AD' -> Unit
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() && !fuzzy && out.isNotEmpty() -> {
                    val joined = Normalizer.normalize(out.last().toString() + c, Normalizer.Form.NFC)
                    if (joined.length == 1) out.setCharAt(out.lastIndex, joined[0]) else put(c, i)
                }
                fuzzy -> Normalizer.normalize(c.lowercase(), Normalizer.Form.NFD).forEach {
                    if (Character.getType(it) != Character.NON_SPACING_MARK.toInt()) put(it, i)
                }
                else -> put(c, i)
            }
        }
        at += source.length
        return Folded(out.toString(), at.toIntArray())
    }

    private fun String.previousSolid(i: Int): Char? {
        var k = i - 1
        while (k >= 0 && this[k].isSpace()) k--
        return getOrNull(k)
    }

    /** Toutes les places de [needle] dans [text]: à l'identique si possible, sinon à la typographie près. */
    fun find(text: String, needle: String): List<IntRange> {
        if (needle.isBlank()) return emptyList()
        occurrences(text, needle).map { it until it + needle.length }.ifEmpty { null }?.let { return it }
        val hay = fold(text)
        val n = fold(needle.trim()).text.trim()
        if (n.isEmpty()) return emptyList()
        return occurrences(hay.text, n).map { hay.at[it]..endOf(text, hay, it + n.length) }
    }

    private fun endOf(text: String, f: Folded, foldedEnd: Int): Int {
        var end = f.at[foldedEnd - 1]
        // Accent combinant rattaché au dernier caractère.
        while (end + 1 < text.length && Character.getType(text[end + 1]) == Character.NON_SPACING_MARK.toInt()) end++
        return end
    }

    /** Places des mots de [term], sans tenir compte de la casse ni des accents. */
    fun search(text: Folded, term: String): List<Int> {
        val n = fold(term, fuzzy = true).text.trim()
        return if (n.isEmpty()) emptyList() else occurrences(text.text, n).map { text.at[it] }
    }

    private fun occurrences(text: String, needle: String): List<Int> {
        val out = ArrayList<Int>()
        var i = text.indexOf(needle)
        while (i >= 0) {
            out += i
            i = text.indexOf(needle, i + needle.length)
        }
        return out
    }

    /** Écrit [new] avec les apostrophes et les espaces insécables de [text], pour ne pas mélanger deux typographies. */
    fun harmonize(text: String, new: String): String {
        var out = new
        if ('’' in text && '\'' !in text) out = out.replace('\'', '’')
        if ('\'' in text && '’' !in text) out = out.replace('’', '\'')
        Regex("[\u00A0\u202F](?=[?!:;»])").find(text)?.let { space ->
            out = out.replace(Regex(" (?=[?!:;»])"), space.value).replace("« ", "«" + space.value)
        }
        return out
    }

    /** Remplace [range] par [new] sans laisser d'espace double ni de ligne vide en trop. */
    fun replace(text: String, range: IntRange, new: String): String {
        val old = text.substring(range)
        val with = harmonize(text, if (old.first().isSpace() || old.last().isSpace()) new else new.trim())
        val head = text.substring(0, range.first)
        val tail = text.substring(range.last + 1)
        if (with.isNotBlank()) return head + with + tail
        val startsLine = head.isEmpty() || head.last() == '\n'
        val endsLine = tail.isEmpty() || tail.first() == '\n'
        return when {
            startsLine && endsLine -> {
                val before = head.trimEnd('\n')
                val after = tail.trimStart('\n')
                if (before.isEmpty() || after.isEmpty()) before + after
                else before + "\n".repeat(maxOf(head.length - before.length, tail.length - after.length)) + after
            }
            startsLine -> head + tail.trimStart { it != '\n' && it.isSpace() }
            endsLine || tail.first().isSpace() || tail.first() in ".," -> head.trimEnd { it != '\n' && it.isSpace() } + tail
            else -> head + tail
        }
    }

    private fun Char.isSpace() = isWhitespace() || this == '\u00A0' || this == '\u202F'

    /** Phrase de [text] la plus proche de [needle] (mots communs), null si rien n'y ressemble. */
    fun nearest(text: String, needle: String): String? {
        val wanted = words(needle)
        if (wanted.isEmpty()) return null
        return Regex("[^.!?…\n]+[.!?…»\"]*").findAll(text).map { it.value.trim() }.filter { it.isNotEmpty() }
            .map { it to words(it).count { w -> w in wanted }.toDouble() / wanted.size }
            .maxByOrNull { it.second }?.takeIf { it.second >= 0.4 }?.first
    }

    private fun words(s: String): Set<String> =
        fold(s, fuzzy = true).text.split(Regex("[^\\p{L}\\p{N}]+")).filterTo(HashSet()) { it.length > 2 }
}

/** Différences mot à mot entre deux textes. */
object TextDiff {
    enum class Kind { SAME, REMOVED, ADDED }
    data class Part(val kind: Kind, val text: String)

    private const val MAX_CELLS = 4_000_000L
    private val TOKEN = Regex("\\s+|[\\p{L}\\p{N}]+|[^\\s\\p{L}\\p{N}]")

    fun diff(before: String, after: String): List<Part> {
        val a = TOKEN.findAll(before).map { it.value }.toList()
        val b = TOKEN.findAll(after).map { it.value }.toList()
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var end = 0
        while (end < a.size - start && end < b.size - start && a[a.size - 1 - end] == b[b.size - 1 - end]) end++
        val x = a.subList(start, a.size - end)
        val y = b.subList(start, b.size - end)
        val out = ArrayList<Part>()
        fun add(kind: Kind, text: String) {
            if (text.isEmpty()) return
            val last = out.lastOrNull()
            if (last?.kind == kind) out[out.lastIndex] = Part(kind, last.text + text) else out += Part(kind, text)
        }
        add(Kind.SAME, a.subList(0, start).joinToString(""))
        if (x.size.toLong() * y.size > MAX_CELLS) {
            add(Kind.REMOVED, x.joinToString(""))
            add(Kind.ADDED, y.joinToString(""))
        } else {
            // Plus longue sous-suite commune.
            val lcs = Array(x.size + 1) { IntArray(y.size + 1) }
            for (i in x.indices.reversed()) for (j in y.indices.reversed()) {
                lcs[i][j] = if (x[i] == y[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
            var i = 0
            var j = 0
            val removed = StringBuilder()
            val added = StringBuilder()
            fun flush() {
                add(Kind.REMOVED, removed.toString())
                add(Kind.ADDED, added.toString())
                removed.clear()
                added.clear()
            }
            while (i < x.size || j < y.size) {
                when {
                    i < x.size && j < y.size && x[i] == y[j] -> {
                        // Une espace commune entre deux changements ne les sépare pas: plus lisible.
                        val glue = x[i].isBlank() && '\n' !in x[i] && (removed.isNotEmpty() || added.isNotEmpty()) &&
                            i + 1 < x.size && j + 1 < y.size && x[i + 1] != y[j + 1]
                        if (glue) { removed.append(x[i]); added.append(y[j]) } else { flush(); add(Kind.SAME, x[i]) }
                        i++
                        j++
                    }
                    j >= y.size || (i < x.size && lcs[i + 1][j] >= lcs[i][j + 1]) -> removed.append(x[i++])
                    else -> added.append(y[j++])
                }
            }
            flush()
        }
        add(Kind.SAME, a.subList(a.size - end, a.size).joinToString(""))
        return out
    }

    /** Parties à montrer: les longs passages inchangés sont abrégés autour des changements. */
    fun excerpt(parts: List<Part>, around: Int = 70): List<Part> = parts.mapIndexed { i, p ->
        if (p.kind != Kind.SAME) return@mapIndexed p
        val head = if (i == 0) "" else p.text.take(around)
        val tail = if (i == parts.lastIndex) "" else p.text.takeLast(around)
        if (p.text.length <= head.length + tail.length + 12) p else {
            Part(Kind.SAME, head.substringBeforeLast(' ', head).let { if (it.isEmpty()) "" else "$it " } + "[…]" + tail.substringAfter(' ', tail).let { if (it.isEmpty()) "" else " $it" })
        }
    }
}
