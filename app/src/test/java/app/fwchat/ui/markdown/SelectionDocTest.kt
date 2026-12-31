package app.fwchat.ui.markdown

import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import app.fwchat.ui.markdown.SelectionDoc.Kind
import org.junit.Assert.assertEquals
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

    /** Les morceaux d'un paragraphe geant se recollent sans perdre ni ajouter de saut de ligne. */
    @Test
    fun chunksGlueBackExactly() {
        val style = buildMarkdownStyle(lightColorScheme(), Typography(), androidx.compose.ui.text.TextStyle())
        val lines = (1..900).joinToString("\n") { "ligne **$it** avec du `texte` et des mots" }
        val plainLines = (1..900).joinToString("\n") { "ligne $it avec des mots simples" }
        for (md in listOf("a **b *c*** `d` [e](https://x.fr) ![f](https://x.fr) \\(g\\)\nh  \ni &amp; j", lines, plainLines, "mot ".repeat(5000))) {
            val p = parseMarkdown(md).single() as MdParagraph
            val glued = p.chunks.indices.joinToString("") { c ->
                (if (c > 0 && p.chunkAbsorbedBreak(c)) "\n" else "") + buildInlineText(p.chunks[c], style, null).text
            }
            assertEquals(SelectionDoc.of(listOf(p)).text, glued)
        }
    }
}
