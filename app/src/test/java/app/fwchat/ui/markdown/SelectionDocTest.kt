package app.fwchat.ui.markdown

import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import app.fwchat.ui.markdown.SelectionDoc.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionDocTest {
    private fun doc(md: String) = SelectionDoc.of(parseMarkdown(md))
    private fun SelectionDoc.of(kind: Kind) = spans.filter { it.kind == kind }.map { text.substring(it.start, it.end) }

    @Test
    fun everyBlockReadsAsItLooks() {
        val md = """
            # Titre *fort*

            Un **gras**, `code`, ~~non~~ et [lien](https://a.fr).
            Suite

            - un
            - deux
              - bis
            - [x] fait

            3. trois
            4. quatre

               suite

            > cité
            >
            > encore

            | A | B |
            |---|---|
            | 1 | **2** |

            ---

            ![carte](https://a.fr/i.png)
        """.trimIndent()
        val d = doc(md)
        assertEquals(
            "Titre fort\n\nUn gras, code, non et lien.\nSuite\n\n• un\n• deux\n  ◦ bis\n☑ fait\n\n3. trois\n\n4. quatre\n\n   suite\n\n" +
                "cité\n\nencore\n\nA\tB\n1\t2\n\n———\n\n[Image : carte]",
            d.text,
        )
        assertEquals(listOf("Titre fort"), d.of(Kind.HEADING))
        assertEquals(listOf("gras", "A\tB", "2"), d.of(Kind.BOLD))
        assertEquals(listOf("fort"), d.of(Kind.ITALIC))
        assertEquals(listOf("code"), d.of(Kind.MONO))
        assertEquals(listOf("non"), d.of(Kind.STRIKE))
        assertEquals(listOf("lien", "[Image : carte]"), d.of(Kind.LINK))
        assertEquals(listOf("cité\n\nencore"), d.of(Kind.QUOTE))
    }

    @Test
    fun codeAndFormulasStayExact() {
        val code = "fun f() {\n    val x = 1  // *pas gras*\n\n    return\n}"
        assertEquals("Avant\n\n$code\n\nAprès", doc("Avant\n\n```kotlin\n$code\n```\n\nAprès").text)
        assertEquals("jamais decale par la puce", "• item\n$code", doc("- item\n" + "```\n$code\n```".prependIndent("  ")).text)
        assertTrue("x^2" in doc("$$\nx^2\n$$").text)
        assertTrue("\\frac{a}{b}" in doc("Soit \\(\\frac{a}{b}\\) ici").text)
    }

    /** Chaque morceau affiche se retrouve a sa place, meme quand le texte se repete. */
    @Test
    fun aPressedPlaceIsFoundInTheWholeText() {
        val blocks = parseMarkdown("Pareil ici\n\nPareil ici\n\n- Pareil ici\n\n| Pareil | ici |\n|--|--|\n| Pareil | ici |\n\n```\nPareil\nici\n```")
        val d = SelectionDoc.of(blocks)
        fun at(leaf: Any, offset: Int) = d.offsetOf(SelectionPosition.InLeaf(leaf, offset))!!
        assertEquals(d.text.indexOf("ici", 15), at((blocks[1] as MdParagraph).inlines, 7))
        val item = (blocks[2] as MdList).items[0].blocks[0] as MdParagraph
        assertEquals(d.text.indexOf("• ") + 2, at(item.inlines, 0))
        val table = blocks[3] as MdTable
        assertEquals("ici", d.text.substring(at(table.rows[0][1], 0)).take(3))
        assertTrue(at(table.rows[0][1], 0) > at(table.header[1], 0))
        assertEquals(d.text.lastIndexOf("ici"), at(blocks[4], 7))
        assertEquals("une espace vise un mot", d.text.indexOf("ici") - 2, at((blocks[0] as MdParagraph).inlines, 6))
        assertNull(d.offsetOf(SelectionPosition.InLeaf(Any(), 0)))
        assertEquals(d.text.indexOf("ici"), d.offsetOf(SelectionPosition.AfterVisible(6)))
        assertNull(SelectionDoc.plain("").offsetOf(SelectionPosition.Absolute(0)))
        assertEquals(2, SelectionDoc.plain("a b").offsetOf(SelectionPosition.Absolute(9)))
    }

    /** Le texte des morceaux est exactement celui dessine: les positions se correspondent un pour un. */
    @Test
    fun leavesMatchTheRenderedText() {
        val style = buildMarkdownStyle(lightColorScheme(), Typography(), androidx.compose.ui.text.TextStyle())
        val long = (1..900).joinToString("\n") { "ligne **$it** avec du `texte` et des mots" }
        for (md in listOf("a **b *c*** `d` [e](https://x.fr) ![f](https://x.fr) \\(g\\)\nh  \ni &amp; j", long, "mot ".repeat(5000))) {
            val p = parseMarkdown(md).single() as MdParagraph
            val d = SelectionDoc.of(listOf(p))
            assertEquals(buildInlineText(p.inlines, style, null).text, d.text)
            for (chunk in p.chunks) {
                val shown = buildInlineText(chunk, style, null).text
                val k = shown.indexOfLast { !it.isWhitespace() }
                val at = d.offsetOf(SelectionPosition.InLeaf(chunk, k))!!
                assertEquals(shown.substring(maxOf(0, k - 20), k + 1), d.text.substring(maxOf(0, at - minOf(20, k)), at + 1))
            }
        }
    }
}
