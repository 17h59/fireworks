package app.fwchat.data.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.fwchat.domain.ImageImportException
import app.fwchat.domain.ImageLevel
import app.fwchat.domain.ImageStore
import app.fwchat.domain.NaturalOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ImageFileStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var store: ImageFileStore
    private var now = System.currentTimeMillis()

    @Before
    fun setUp() {
        dir = File(tmp.root, "images")
        store = ImageFileStore(
            ApplicationProvider.getApplicationContext<Context>(), dir, File(tmp.root, "cache"), clock = { now },
            // Robolectric ne sait pas decoder depuis un descripteur de fichier (ContentResolver).
            open = { ImageDecoder.createSource(java.nio.ByteBuffer.wrap(File(it.path!!).readBytes())) },
        )
    }

    /** Moitie gauche rouge, moitie droite bleue. */
    private fun picture(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        c.drawColor(Color.BLUE)
        c.drawRect(0f, 0f, w / 2f, h.toFloat(), Paint().apply { color = Color.RED })
    }
    private fun Bitmap.bytes(format: Bitmap.CompressFormat) = ByteArrayOutputStream().also { compress(format, 95, it) }.toByteArray()
    private fun source(name: String, bytes: ByteArray): String =
        File(tmp.root, name).also { it.writeBytes(bytes) }.let { Uri.fromFile(it).toString() }
    private fun decoded(name: String) = BitmapFactory.decodeFile(store.file(name)!!.path)
    private fun near(expected: Int, actual: Int) = assertTrue(
        "attendu ${Integer.toHexString(expected)}, obtenu ${Integer.toHexString(actual)}",
        listOf(Color.red(expected) - Color.red(actual), Color.green(expected) - Color.green(actual), Color.blue(expected) - Color.blue(actual))
            .all { abs(it) < 40 },
    )

    /** Insere un bloc EXIF: orientation 6 (a tourner de 90 degres) et un texte repere. */
    private fun withExif(jpeg: ByteArray): ByteArray {
        val tiff = byteArrayOf(
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1,
            0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0,
        ) + "GPS-SECRET".toByteArray()
        val payload = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        val length = payload.size + 2
        return jpeg.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) +
            payload + jpeg.copyOfRange(2, jpeg.size)
    }

    @Test
    fun largePictureIsReducedAndKeepsItsProportions() = runBlocking {
        val name = store.import(source("a.jpg", picture(3000, 1500).bytes(Bitmap.CompressFormat.JPEG))).single()
        assertTrue(ImageStore.isValidName(name))
        val b = decoded(name)
        assertEquals(1568 to 784, b.width to b.height)
        near(Color.RED, b.getPixel(100, 400))
        near(Color.BLUE, b.getPixel(1400, 400))
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun smallPictureIsNotEnlarged() = runBlocking {
        val b = decoded(store.import(source("a.png", picture(200, 100).bytes(Bitmap.CompressFormat.PNG))).single())
        assertEquals(200 to 100, b.width to b.height)
    }

    @Test
    fun orientationIsAppliedAndMetadataRemoved() = runBlocking {
        val bytes = withExif(picture(400, 200).bytes(Bitmap.CompressFormat.JPEG))
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains("GPS-SECRET"))
        val name = store.import(source("exif.jpg", bytes)).single()
        val b = decoded(name)
        assertEquals(200 to 400, b.width to b.height)
        near(Color.RED, b.getPixel(100, 50))
        near(Color.BLUE, b.getPixel(100, 350))
        val stored = String(store.file(name)!!.readBytes(), Charsets.ISO_8859_1)
        assertFalse(stored.contains("GPS-SECRET"))
        assertFalse(stored.contains("Exif"))
    }

    @Test
    fun transparencyBecomesWhite() = runBlocking {
        val empty = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888)
        near(Color.WHITE, decoded(store.import(source("t.png", empty.bytes(Bitmap.CompressFormat.PNG))).single()).getPixel(25, 25))
    }

    @Test
    fun webtoonStripIsCutFromTopToBottom() = runBlocking {
        val strip = Bitmap.createBitmap(400, 4000, Bitmap.Config.ARGB_8888)
        val c = Canvas(strip)
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
        colors.forEachIndexed { i, color -> c.drawRect(0f, i * 1000f, 400f, (i + 1) * 1000f, Paint().apply { this.color = color }) }
        val names = store.import(source("strip.png", strip.bytes(Bitmap.CompressFormat.PNG)))
        assertTrue("${names.size}", names.size in 5..6)
        val parts = names.map(::decoded)
        assertTrue(parts.all { it.width == 400 && it.height == 800 })
        near(Color.RED, parts.first().getPixel(200, 5))
        near(Color.YELLOW, parts.last().getPixel(200, 795))
    }

    @Test
    fun slicesCoverEverythingAndOverlap() {
        for (h in listOf(3000, 4000, 9999, 20000)) {
            val s = ImageFileStore.sliceRanges(800, h)
            assertEquals(0, s.first().first)
            assertEquals(h, s.last().second)
            s.zipWithNext { a, b -> assertTrue("$h: $a $b", b.first < a.second && b.first > a.first) }
            assertTrue(s.all { it.second - it.first == 1600 })
        }
        assertEquals(listOf(0 to 1000), ImageFileStore.sliceRanges(800, 1000))
    }

    /** Certains telephones (captures Xiaomi) enregistrent des JPEG sans fin, completes par des zeros. */
    @Test
    fun incompleteJpegIsAcceptedWithWhatItContains() = runBlocking {
        val whole = picture(1080, 1448).bytes(Bitmap.CompressFormat.JPEG)
        val cut = whole.copyOf(whole.size * 9 / 10)
        for ((name, bytes) in listOf("coupe" to cut, "zeros" to cut + ByteArray(4096))) {
            val out = decoded(store.import(source("$name.jpg", bytes)).single())
            assertEquals(1080, out.width)
            assertEquals(1448, out.height)
            val expected = picture(1080, 1448).getPixel(200, 200)
            near(Color.red(expected), Color.red(out.getPixel(200, 200)))
            near(Color.blue(expected), Color.blue(out.getPixel(200, 200)))
        }
    }

    @Test
    fun unreadableFilesGiveAClearMessageAndLeaveNothing() = runBlocking {
        val good = picture(100, 100).bytes(Bitmap.CompressFormat.JPEG)
        val sources = listOf(
            source("x.jpg", "pas une image".toByteArray()), source("vide.jpg", byteArrayOf()),
            source("coupe.jpg", good.copyOf(40)), Uri.fromFile(File(tmp.root, "absent.jpg")).toString(),
        )
        for (s in sources) {
            try {
                store.import(s)
                fail("exception attendue pour $s")
            } catch (e: ImageImportException) {
                assertTrue(e.message!!.contains("illisible"))
            }
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun lighterCopiesShrinkAndLeaveTheOriginalAlone() = runBlocking {
        val noisy = Bitmap.createBitmap(1024, 1568, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(1)
        noisy.setPixels(IntArray(1024 * 1568) { 0xFF000000.toInt() or random.nextInt(0xFFFFFF) }, 0, 1024, 0, 0, 1024, 1568)
        val name = store.import(source("n.png", noisy.bytes(Bitmap.CompressFormat.PNG))).single()
        val original = store.file(name)!!.readBytes()
        val sizes = ImageLevel.entries.map { store.lighter(name, it)!!.length() }
        assertTrue("$sizes", original.size > sizes[0] && sizes[0] > sizes[1] && sizes[1] > sizes[2])
        val b = BitmapFactory.decodeFile(store.lighter(name, ImageLevel.MINIMUM)!!.path)
        assertEquals(1200, b.height)
        assertTrue(original.contentEquals(store.file(name)!!.readBytes()))
        store.delete(listOf(name))
        assertNull(store.file(name))
        assertTrue(File(tmp.root, "cache").listFiles().orEmpty().isEmpty())
        assertNull(store.lighter(name, ImageLevel.LIGHT))
    }

    @Test
    fun onlyOldUnusedFilesAreCleaned() = runBlocking {
        val png = picture(10, 10).bytes(Bitmap.CompressFormat.PNG)
        val (used, old, recent) = List(3) { store.import(source("p$it.png", png)).single() }
        now += ImageStore.ORPHAN_MIN_AGE_MS + 60_000
        store.file(recent)!!.setLastModified(now - 1000)
        store.deleteOrphans(setOf(used))
        assertNotNull(store.file(used))
        assertNotNull(store.file(recent))
        assertNull(store.file(old))
    }

    @Test
    fun namesNeverEscapeTheFolder() {
        for (bad in listOf("../x.jpg", "/etc/passwd", "a.jpg", "", "00000000-0000-0000-0000-000000000001.jpg/../../x")) {
            assertNull(bad, store.target(bad))
            assertNull(bad, store.file(bad))
        }
    }

    @Test
    fun filesAreSortedLikeAReaderWould() = runBlocking {
        val names = listOf("page10.jpg", "Page2.jpg", "page1.jpg", "page2b.jpg", "couverture.jpg", "page007.jpg")
        assertEquals(
            listOf("couverture.jpg", "page1.jpg", "Page2.jpg", "page2b.jpg", "page007.jpg", "page10.jpg"),
            names.sortedWith(NaturalOrder),
        )
        val uris = names.map { "file:///sd/BD/$it" }
        assertEquals(names.sortedWith(NaturalOrder), store.sortedByFileName(uris).map { it.substringAfterLast('/') })
    }
}
