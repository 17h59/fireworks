package app.fwchat.ui.markdown

/**
 * Texte complet d'un message tel qu'on le LIT (puces, tableaux en colonnes, sans marqueurs markdown), avec sa mise en
 * forme. Kotlin pur.
 */
class SelectionDoc internal constructor(
    val text: String,
    val spans: List<Span>,
) {
    enum class Kind { BOLD, ITALIC, STRIKE, MONO, LINK, HEADING, CODE_BLOCK, QUOTE, TABLE, MUTED }

    /** [level]: niveau de titre. */
    data class Span(val start: Int, val end: Int, val kind: Kind, val level: Int = 0)

    companion object {
        fun plain(text: String) = SelectionDoc(text, emptyList())

        fun of(blocks: List<MdBlock>, softBreakAsNewline: Boolean = true): SelectionDoc =
            Builder(softBreakAsNewline).also { it.blocks(blocks, "\n\n", "", 0) }.build()
    }

    private class Builder(private val softBreakAsNewline: Boolean) {
        private val out = StringBuilder()
        private val spans = ArrayList<Span>()

        fun build() = SelectionDoc(out.toString(), spans)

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
                is MdParagraph -> inlines(b.inlines)
                is MdHeading -> styled(Kind.HEADING, b.level) { inlines(b.inlines) }
                is MdCodeBlock -> styled(Kind.CODE_BLOCK) {
                    out.append(b.code.trimEnd('\n'))
                }
                is MdMathBlock -> styled(Kind.MONO) {
                    out.append(b.text)
                }
                is MdQuote -> styled(Kind.QUOTE) { blocks(b.blocks, if (indent.isEmpty()) "\n\n" else "\n", indent, depth) }
                is MdList -> b.items.forEachIndexed { i, item ->
                    if (i > 0) out.append(if (b.tight) "\n" else "\n\n").append(indent)
                    val marker = listMarker(b, i, depth)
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
            inlines(cell)
            // Une cellule = une ligne, pour que le tableau se colle bien ailleurs.
            for (k in start until out.length) if (out[k] == '\n') out.setCharAt(k, ' ')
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

/** Texte à ouvrir dans la vue de sélection. L'objet est léger: [build] fait le travail, hors du thread principal. */
class SelectionRequest private constructor(private val text: String, private val markdown: Boolean) {
    fun build(): SelectionDoc = if (markdown) SelectionDoc.of(parseMarkdown(text)) else SelectionDoc.plain(text)

    companion object {
        fun markdown(text: String) = SelectionRequest(text, true)
        fun plain(text: String) = SelectionRequest(text, false)
    }
}
