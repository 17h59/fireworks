package app.fwchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatEditsTest {
    private fun message(id: String, role: Role, text: String) =
        Message(id, "c", null, role, text, null, null, 0, 0, null, MessageStatus.COMPLETE, null, null, false, null, null, null)

    private fun desk(vararg texts: String) =
        EditDesk(texts.mapIndexed { i, t -> message("m$i", if (i % 2 == 0) Role.USER else Role.ASSISTANT, t) })

    private fun EditDesk.swap(old: String, new: String, all: Boolean = false): String {
        assertNull(replace(1, old, new, all))
        return text(1)!!
    }

    @Test
    fun matchingIgnoresTypography() {
        val nb = '\u00A0'
        assertEquals("«${nb}L’été,${nb}» dit-elle.", desk("«${nb}L’hiver…${nb}» dit-elle.").swap("\"L'hiver...\"", "«${nb}L'été,${nb}»"))
        assertEquals("Il s’assit et but.", desk("Il s’assit  et\nfuma.").swap("s'assit et fuma", "s'assit et but"))
        assertEquals("Il but – puis dormit.", desk("Il fuma\u202F– puis dormit.").swap("Il fuma - puis", "Il but – puis"))
        assertEquals("accents decomposes", "Une étoile.", desk("Une fume\u0301e.").swap("fumée", "étoile"))
        assertEquals("nbsp du texte repris", "Quoi${nb}! Non${nb}?", desk("Quoi${nb}! Oui${nb}?").swap("Oui ?", "Non ?"))
    }

    @Test
    fun accentsAndCaseMatterForEditsButNotForSearch() {
        val d = desk("La fumée monte.", "Il FUMA.")
        assertNotNull(d.replace(1, "la fumee", "x", false))
        val found = d.find(listOf("fum"), 5000)
        assertTrue(found, "Message 1 (utilisateur)" in found && "Message 2 (IA)" in found)
        assertTrue("Aucun" in d.find(listOf("briquet"), 5000))
    }

    @Test
    fun removingLeavesNoHoles() {
        assertEquals("Elle attend ici.", desk("Elle attend, cigarette aux lèvres, ici.").swap(", cigarette aux lèvres,", ""))
        assertEquals("Elle rit.", desk("Elle rit fort.").swap("fort", ""))
        assertEquals("Un.\n\nTrois.", desk("Un.\n\nDeux.\n\nTrois.").swap("Deux.", ""))
        assertEquals("- a\n- c", desk("- a\n- b\n- c").swap("- b", ""))
        assertEquals("Fin.", desk("Il fume. Fin.").swap("Il fume.", ""))
    }

    @Test
    fun errorsHelpTheModel() {
        val d = desk("Mira alluma sa pipe près du feu. Elle rit. Elle rit.", "Un briquet.")
        assertTrue("2 fois" in d.replace(1, "Elle rit.", "Elle sourit.", false)!!)
        assertTrue("Passage le plus proche : Mira alluma sa pipe" in d.replace(1, "Mira alluma la pipe près d'un feu", "x", false)!!)
        assertTrue("il est dans : 2" in d.replace(1, "Un briquet", "x", false)!!)
        assertTrue("n'existe pas" in d.replace(9, "a", "b", false)!!)
        assertTrue("Il n'y a pas de résumé" in d.replace(0, "a", "b", false)!!)
        assertTrue("vide" in d.replace(2, "Un briquet.", " ", false)!!)
        assertTrue(d.changed.isEmpty())
        assertNull(d.replace(1, "Elle rit.", "Elle sourit.", true))
        assertTrue("déjà fait" in d.replace(1, "Elle rit fort", "Elle sourit.", false)!!)
        assertEquals(listOf(1), d.changed)
        assertEquals("un changement annule disparait du lot", 0, d.also { it.replace(1, "Elle sourit.", "Elle rit.", true) }.plan().size)
    }

    @Test
    fun aBigCutMustBeConfirmed() {
        val long = "Elle fume. " + "Une phrase sans rapport. ".repeat(12).trim()
        val d = desk(long + " Fin.")
        assertTrue("d'un coup" in d.replace(1, long, "Elle lit.", false)!!)
        assertTrue(d.changed.isEmpty())
        assertNull(d.replace(1, long, "Elle lit.", false))
        assertEquals("Elle lit. Fin.", d.text(1))
        assertTrue("Une phrase sans rapport." in d.review(5000)!!)
        assertNull("une seule fois", d.review(5000))
    }

    @Test
    fun aRewriteMustNotSummarize() {
        val long = "Une phrase assez longue pour compter. ".repeat(10).trim()
        val d = desk(long)
        assertTrue("plus court" in d.rewrite(1, "Court.")!!)
        assertEquals(long, d.text(1))
        assertNull("confirme", d.rewrite(1, "Court."))
        assertEquals("Court.", d.text(1))
    }

    @Test
    fun longMessagesAreReadInParts() {
        val long = (1..400).joinToString("\n") { "Ligne numero $it" }
        val d = desk("Un.", long, "Trois.")
        val first = d.read(1, 3, 0, 1000)
        assertTrue(first, first.length <= 1100 && "Un." in first && "[Suite : from=2, to=3]" in first)
        var offset = 0
        val whole = StringBuilder()
        while (true) {
            val part = d.read(2, 3, offset, 1000)
            whole.append(part)
            offset = Regex("offset=(\\d+)").find(part)?.groupValues?.get(1)?.toInt() ?: break
        }
        assertTrue((1..400).all { "Ligne numero $it" in whole } && "Trois." in whole)
        assertTrue("de 1 à 3" in d.read(7, 9, 0, 1000))
    }

    @Test
    fun searchesStayWithinTheirBudgetAndNameTheRest() {
        val d = desk(*Array(40) { "Elle fume encore une cigarette au bord de la fenêtre ouverte." })
        val found = d.find(listOf("cigar", "fum"), 900)
        assertTrue(found, found.length < 1300 && "Passages aussi dans" in found && "40" in found)
    }

    @Test
    fun theSummaryIsNumberZero() {
        val c = Compaction("k", "c", "m0", CompactionKind.STORY, "Mira fume.", "m", 0, 0)
        val d = EditDesk(listOf(message("m0", Role.USER, "a")), c)
        assertNull(d.replace(0, "Mira fume.", "Mira lit.", false))
        assertEquals(listOf(PlannedEdit("k", true, "Mira fume.", "Mira lit.")), d.plan())
    }

    @Test
    fun diffsRebuildBothTexts() {
        val before = "Mira tira sur sa cigarette, puis regarda la mer. Tomas rit."
        val after = "Mira but une gorgée de thé, puis regarda la mer. Tomas rit."
        val parts = TextDiff.diff(before, after)
        assertEquals(before, parts.filter { it.kind != TextDiff.Kind.ADDED }.joinToString("") { it.text })
        assertEquals(after, parts.filter { it.kind != TextDiff.Kind.REMOVED }.joinToString("") { it.text })
        assertEquals(TextDiff.Part(TextDiff.Kind.SAME, "Mira "), parts.first())
        assertEquals(", puis regarda la mer. Tomas rit.", parts.last().text)
        assertEquals(listOf(TextDiff.Part(TextDiff.Kind.SAME, "a")), TextDiff.diff("a", "a"))
        val long = "mot ".repeat(500)
        val short = TextDiff.excerpt(TextDiff.diff(long + "fume" + " fin".repeat(500), long + "lit" + " fin".repeat(500)))
        assertTrue(short.sumOf { it.text.length } < 250 && short.any { "[…]" in it.text })
    }

    @Test
    fun onlyRequestsForChangeCount() {
        for (q in listOf("ce personnage ne doit pas fumer", "enlève la cigarette partout", "La chronologie n'est pas claire, corrige", "Mira ne devrait pas fumer", "j'aimerais que ça soit au printemps")) {
            assertTrue(q, AsideText.mayAskChange(q))
        }
        for (q in listOf("Qui est Mira ?", "Combien de temps s'est écoulé ?", "oui vas-y")) assertFalse(q, AsideText.mayAskChange(q))
        assertTrue(AsideText.mayAskChange("oui vas-y", followUp = true))
    }
}
