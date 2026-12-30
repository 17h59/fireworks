package app.fwchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlGateTest {
    @Test
    fun onlyKnownAddressesMayBeRead() {
        val gate = UrlGate(listOf("https://exemple.fr/article?id=3#haut"))
        assertTrue(gate.allows("https://exemple.fr/article?id=3"))
        assertTrue(gate.allows("http://EXEMPLE.fr/article/?id=3"))
        assertFalse("donnees glissees dans l'adresse", gate.allows("https://exemple.fr/article?id=3&secret=abc"))
        assertFalse(gate.allows("https://exemple.fr/autre"))
        assertFalse(gate.allows("https://exemple.fr.mechant.com/article?id=3"))
        gate.allow("https://exemple.fr/autre")
        assertTrue(gate.allows("https://exemple.fr/autre/"))
    }

    @Test
    fun localOrOddAddressesAreNeverAccepted() {
        for (url in listOf(
            "http://localhost/x", "http://127.0.0.1/", "http://192.168.1.1/admin", "http://[::1]/", "http://2130706433/", "http://0x7f.0.0.1/",
            "http://routeur.local/", "http://nas.lan/", "http://intranet/", "ftp://exemple.fr/", "file:///etc/passwd", "javascript:alert(1)",
            "https://user:pass@exemple.fr/", "pas une adresse", "",
        )) {
            assertNull(url, UrlGate.normalize(url))
            assertFalse(url, UrlGate(listOf(url)).allows(url))
        }
        assertEquals("exemple.fr:8443/a", UrlGate.normalize("https://exemple.fr:8443/a/"))
    }

    @Test
    fun addressesAreFoundInAMessage() {
        assertEquals(
            listOf("https://a.fr/x", "http://b.org/w_(c)", "https://c.net/?q=1&r=2"),
            UrlGate.urlsIn("Lis https://a.fr/x, puis (http://b.org/w_(c)) et « https://c.net/?q=1&r=2 »."),
        )
    }
}
