package app.fwchat.ui.markdown

import java.util.IdentityHashMap

/**
 * Texte complet d'un message tel qu'on le LIT (puces, tableaux en colonnes, sans marqueurs markdown), avec sa mise en
 * forme et la position de chaque morceau affiché dans le chat. Kotlin pur.
 */
class SelectionDoc internal constructor(
    val text: String,
    val spans: List<Span>,
    private val leaves: IdentityHashMap<Any, Int>,
) {
    enum class Kind { BOLD, ITALIC, STRIKE, MONO, LINK, HEADING, CODE_BLOCK, QUOTE, TABLE, MUTED }

    /** [level]: niveau de titre. */
    data class Span(val start: Int, val end: Int, val kind: Kind, val level: Int = 0)

    /** Position dans [text], null si l'endroit pressé n'a pas été retrouvé. */
    fun offsetOf(position: SelectionPosition): Int? {
        if (text.isEmpty()) return null
        val at = when (position) {
            is SelectionPosition.InLeaf -> leaves[position.leaf]?.plus(position.offset)
            is SelectionPosition.Absolute -> position.offset
            is SelectionPosition.AfterVisible -> {
                var left = position.count
                text.indices.firstOrNull { !text[it].isWhitespace() && left-- == 0 }
            }
        } ?: return null
        return nearestVisible(at.coerceIn(0, text.length - 1))
    }

    /** Presser une espace ou une fin de ligne vise le mot voisin. */
    private fun nearestVisible(at: Int): Int? {
        for (d in 0..text.length) {
            if (at - d >= 0 && !text[at - d].isWhitespace()) return at - d
            if (at + d < text.length && !text[at + d].isWhitespace()) return at + d
        }
        return null
    }

    companion object {
        fun plain(text: String) = SelectionDoc(text, emptyList(), IdentityHashMap())

        fun of(blocks: List<MdBlock>, softBreakAsNewline: Boolean = true): SelectionDoc =
            Builder(softBreakAsNewline).also { it.blocks(blocks, "\n\n", "", 0) }.build()
    }

    private class Builder(private val softBreakAsNewline: Boolean) {
        private val out = StringBuilder()
        private val spans = ArrayList<Span>()
        private val leaves = IdentityHashMap<Any, Int>()

        fun build() = SelectionDoc(out.toString(), spans, leaves)

        private inline fun styled(kind: Kind, level: Int = 0, block: () -> Unit) {
            val start = out.length
            val slot = spans.size
            block()
            if (out.length > start) spans.add(slot, Span(start, out.length, kind, level))
        }

        fun blocks(blocks: List<MdBlock>, separator: String, indent: String, depth: Int) {
            var first = true
            for (b in blocks) {
                if (b is MdParagraph && b.inlines.isEmpty() || b is MdHeading && b.inlines.isEmpty()) continue
                val raw = b is MdCodeBlock || b is MdMathBlock || b is MdTable
                if (!first) {
                    out.append(separator)
                    if (!raw) out.append(indent)
                } else if (raw && indent.isNotEmpty()) {
                    out.append('\n') // code exact, jamais décalé par la puce
                }
                first = false
                block(b, indent, depth)
            }
        }

        private fun block(b: MdBlock, indent: String, depth: Int) {
            when (b) {
                is MdParagraph -> {
                    leaf(b.inlines)
                    if (b.chunks.size > 1) chunks(b)
                }
                is MdHeading -> styled(Kind.HEADING, b.level) { leaf(b.inlines) }
                is MdCodeBlock -> styled(Kind.CODE_BLOCK) {
                    leaves[b] = out.length
                    out.append(b.code.trimEnd('\n'))
                }
                is MdMathBlock -> styled(Kind.MONO) {
                    leaves[b] = out.length
                    out.append(b.text)
                }
                is MdQuote -> styled(Kind.QUOTE) { blocks(b.blocks, if (indent.isEmpty()) "\n\n" else "\n", indent, depth) }
                is MdList -> b.items.forEachIndexed { i, item ->
                    if (i > 0) out.append(if (b.tight) "\n" else "\n\n").append(indent)
                    val marker = when {
                        item.checked == true -> "☑ "
                        item.checked == false -> "☐ "
                        b.ordered -> "${b.start + i}. "
                        else -> BULLETS[depth % BULLETS.size] + " "
                    }
                    styled(Kind.MUTED) { out.append(marker) }
                    blocks(item.blocks, if (b.tight) "\n" else "\n\n", indent + " ".repeat(marker.length), depth + 1)
                }
                is MdTable -> styled(Kind.TABLE) {
                    styled(Kind.BOLD) { row(b.header) }
                    for (r in b.rows) {
                        out.append('\n')
                        row(r)
                    }
                }
                MdRule -> styled(Kind.MUTED) { out.append("———") }
            }
        }

        private fun row(cells: List<List<MdInline>>) = cells.forEachIndexed { i, cell ->
            if (i > 0) out.append('\t')
            val start = out.length
            leaf(cell)
            // Une cellule = une ligne, pour que le tableau se colle bien ailleurs.
            for (k in start until out.length) if (out[k] == '\n') out.setCharAt(k, ' ')
        }

        private fun leaf(inlines: List<MdInline>) {
            if (inlines.isEmpty()) return
            leaves[inlines] = out.length
            inlines(inlines)
        }

        /** Un paragraphe géant est affiché en morceaux: un saut de ligne a pu disparaître entre deux. */
        private fun chunks(p: MdParagraph) {
            var at = leaves.getValue(p.inlines)
            for (chunk in p.chunks) {
                val piece = Builder(softBreakAsNewline).also { it.inlines(chunk) }.out
                if (!(at + piece.length <= out.length && out.startsWith(piece, at))) at++
                leaves[chunk] = at
                at += piece.length
            }
        }

        private fun inlines(list: List<MdInline>) {
            for (n in list) when (n) {
                is MdText -> out.append(n.text)
                is MdStrong -> styled(Kind.BOLD) { inlines(n.children) }
                is MdEmphasis -> styled(Kind.ITALIC) { inlines(n.children) }
                is MdStrike -> styled(Kind.STRIKE) { inlines(n.children) }
                is MdCode -> styled(Kind.MONO) { out.append(n.code) }
                is MdLink -> styled(Kind.LINK) { inlines(n.children) }
                is MdImage -> styled(Kind.LINK) { out.append(if (n.alt.isBlank()) "[Image]" else "[Image : ${n.alt}]") }
                is MdMath -> out.append(n.raw)
                MdLineBreak -> out.append('\n')
                MdSoftBreak -> out.append(if (softBreakAsNewline) '\n' else ' ')
            }
        }
    }
}

/** Endroit pressé dans le chat. */
sealed interface SelectionPosition {
    /** [offset] dans un morceau affiché: liste d'inlines, bloc de code ou formule, reconnus par identité. */
    class InLeaf(val leaf: Any, val offset: Int) : SelectionPosition
    data class Absolute(val offset: Int) : SelectionPosition
    /** Après [count] caractères visibles (aperçu, dont la mise en page diffère du texte complet). */
    data class AfterVisible(val count: Int) : SelectionPosition
}

/** Texte à ouvrir dans la vue de sélection. L'objet est léger: [build] fait le travail, hors du thread principal. */
class SelectionRequest private constructor(
    private val blocks: List<MdBlock>?,
    private val text: String,
    private val markdown: Boolean,
    private val position: SelectionPosition?,
) {
    class Built(val doc: SelectionDoc, val offset: Int?)

    fun at(position: SelectionPosition) = SelectionRequest(blocks, text, markdown, position)

    fun build(): Built {
        val doc = when {
            blocks != null -> SelectionDoc.of(blocks)
            markdown -> SelectionDoc.of(parseMarkdown(text))
            else -> SelectionDoc.plain(text)
        }
        return Built(doc, position?.let(doc::offsetOf))
    }

    companion object {
        /** [blocks] doivent être les instances affichées. */
        fun blocks(blocks: List<MdBlock>) = SelectionRequest(blocks, "", false, null)
        fun markdown(text: String) = SelectionRequest(null, text, true, null)
        fun plain(text: String) = SelectionRequest(null, text, false, null)
    }
}
