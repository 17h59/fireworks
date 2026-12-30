package app.fwchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsideTextTest {
    @Test
    fun onlyALeadingCommandIsAnAside() {
        assertEquals("qui est Mira ?", AsideText.question("/btw qui est Mira ?"))
        assertEquals("qui ?\nEt où ?", AsideText.question("  /BTW   qui ?\nEt où ?  "))
        assertEquals("sur la ligne", AsideText.question("/Btw\nsur la ligne"))
        for (empty in listOf("/btw", "/btw ", " /btw\n")) assertEquals("", AsideText.question(empty))
        for (plain in listOf("", "/btwfoo", "/btw,", "btw salut", "dis /btw salut", "/bt", "//btw x")) assertNull(plain, AsideText.question(plain))
    }

    @Test
    fun theSuggestionFollowsTheTyping() {
        for (t in listOf("/", "/b", " /BT", "/btw")) assertTrue(t, AsideText.suggests(t))
        for (t in listOf("", " ", "/btw ", "/x", "a /b", "/btwx")) assertFalse(t, AsideText.suggests(t))
    }
}
