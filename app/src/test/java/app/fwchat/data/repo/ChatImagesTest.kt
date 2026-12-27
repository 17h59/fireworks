package app.fwchat.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.db.AppDatabase
import app.fwchat.data.db.inMemory
import app.fwchat.data.image.FakeImageStore
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Images partagees entre branches et forks, menage et sauvegarde. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatImagesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val open = mutableListOf<AppDatabase>()
    private lateinit var store: FakeImageStore
    private lateinit var repo: ChatRepositoryImpl

    private fun device(name: String): Pair<ChatRepositoryImpl, FakeImageStore> {
        val db = AppDatabase.inMemory(ApplicationProvider.getApplicationContext<Context>()).also { open += it }
        val s = FakeImageStore(File(tmp.root, name).also { it.mkdirs() })
        return ChatRepositoryImpl(db, imageStore = s) to s
    }

    @Before
    fun setUp() {
        val d = device("a")
        repo = d.first
        store = d.second
    }

    @After
    fun tearDown() = open.forEach { it.close() }

    private suspend fun chat(r: ChatRepositoryImpl = repo) = r.createChat("m", null, GenParams())

    @Test
    fun titleAndOrder() = runBlocking {
        val names = List(30) { store.put() }.shuffled()
        val c = chat()
        val m = repo.addUserMessage(c, null, "", names)
        assertEquals("Image", repo.getChat(c)!!.title)
        assertEquals(names, repo.getMessage(m.id)!!.images)
        val d = chat()
        repo.addUserMessage(d, null, "Ma BD", names)
        assertEquals("Ma BD", repo.getChat(d)!!.title)
    }

    @Test
    fun deletingAForkOrABranchKeepsSharedImages() = runBlocking {
        val shared = store.put()
        val own = store.put()
        val c = chat()
        val u = repo.addUserMessage(c, null, "x", listOf(shared, own))
        val a = repo.addAssistantPlaceholder(c, u.id, "m")
        repo.finishMessage(a.id, MessageStatus.COMPLETE, "stop", null, null, null, null)
        val fork = repo.fork(c, a.id)
        val branch = repo.editUserAsBranch(u.id, "y", listOf(shared))

        repo.deleteSubtree(u.id)
        assertEquals(setOf(shared, own), store.all()) // le fork les utilise encore
        repo.deleteChat(fork)
        assertEquals(setOf(shared), store.all()) // la branche garde la sienne
        assertEquals(listOf(shared), repo.getMessage(branch.id)!!.images)
        repo.deleteChat(c)
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun editingInPlaceReleasesOnlyRemovedImages() = runBlocking {
        val names = List(3) { store.put() }
        val c = chat()
        val u = repo.addUserMessage(c, null, "x", names)
        repo.editInPlace(u.id, "y")
        assertEquals(names, repo.getMessage(u.id)!!.images)
        repo.editInPlace(u.id, "z", listOf(names[2], names[0]))
        assertEquals(listOf(names[2], names[0]), repo.getMessage(u.id)!!.images)
        assertNull(store.file(names[1]))
        assertNotNull(store.file(names[0]))
    }

    @Test
    fun cleaningSparesUsedImages() = runBlocking {
        val used = store.put()
        store.put()
        repo.addUserMessage(chat(), null, "", listOf(used))
        repo.cleanImages()
        assertEquals(setOf(used), store.all())
    }

    // ------------------------------------------------------------ sauvegarde

    private suspend fun export() = ByteArrayOutputStream().also { repo.exportBackup(it) }.toByteArray()

    private fun entries(zip: ByteArray): Map<String, ByteArray> = ZipInputStream(zip.inputStream()).use { z ->
        generateSequence { z.nextEntry }.associate { it.name to z.readBytes() }
    }
    private fun zip(entries: Map<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    @Test
    fun backupRoundTripIncludesImages() = runBlocking {
        val names = listOf("un", "deux").map { store.put(it.toByteArray()) }
        val c = chat()
        val u = repo.addUserMessage(c, null, "", names)
        val backup = export()

        for (replace in listOf(true, false)) {
            val (other, images) = device("b$replace")
            val old = images.put(1000).let { File(tmp.root, "b$replace/$it").renameTo(File(tmp.root, "b$replace/${images.nameOf(500)}")); images.nameOf(500) }
            other.addUserMessage(chat(other), null, "ancien", listOf(old))
            other.importBackup(backup.inputStream(), replace)
            assertEquals(names, other.getMessage(u.id)!!.images)
            assertEquals(listOf("un", "deux"), names.map(images::text))
            assertEquals(replace, images.file(old) == null)
        }
    }

    @Test
    fun importingTwiceKeepsImages() = runBlocking {
        val name = store.put("un".toByteArray())
        val u = repo.addUserMessage(chat(), null, "", listOf(name))
        val backup = export()
        repo.importBackup(backup.inputStream(), replace = false)
        repo.importBackup(backup.inputStream(), replace = true)
        assertEquals(listOf(name), repo.getMessage(u.id)!!.images)
        assertEquals("un", store.text(name))
    }

    @Test
    fun oldJsonBackupsStillImport() = runBlocking {
        val u = repo.addUserMessage(chat(), null, "Bonjour")
        val v1 = repo.exportAll().replace("\"version\":2", "\"version\":1").replace(Regex(",\"images\":\\[[^]]*]"), "")
        assertTrue(!v1.contains("images"))
        val (other, _) = device("b")
        other.importBackup(v1.byteInputStream(), replace = true)
        assertEquals("Bonjour", other.getMessage(u.id)!!.content)
    }

    @Test
    fun hostileArchivesLeaveNothingBehind() = runBlocking {
        val name = store.put("un".toByteArray())
        repo.addUserMessage(chat(), null, "", listOf(name))
        val good = entries(export())
        val json = good.getValue("sauvegarde.json")
        val jpeg = good.getValue("images/$name")

        // Chemins piegés et image que personne n'utilise: ignorés.
        val (other, images) = device("b")
        val unused = images.nameOf(77)
        other.importBackup(
            zip(mapOf("sauvegarde.json" to json, "images/../../evade.jpg" to jpeg, "../evade2.jpg" to jpeg, "images/$name" to jpeg, "images/$unused" to jpeg)).inputStream(),
            replace = true,
        )
        assertEquals(setOf(name), images.all())
        assertTrue(tmp.root.walk().none { it.name.startsWith("evade") })

        // Archives refusées: aucune image déposée, les chats existants restent.
        val huge = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(BackupArchive.MAX_IMAGE_BYTES.toInt() + 1)
        val bad = listOf(
            zip(mapOf("images/$name" to jpeg)),
            zip(mapOf("images/$name" to jpeg, "sauvegarde.json" to "{}".toByteArray())),
            zip(mapOf("sauvegarde.json" to json, "images/$name" to "MZ".toByteArray())),
            zip(mapOf("sauvegarde.json" to json, "images/$name" to jpeg, "images/$unused" to huge)),
        )
        for ((i, b) in bad.withIndex()) {
            val (target, files) = device("bad$i")
            val kept = target.addUserMessage(chat(target), null, "à garder")
            try {
                target.importBackup(b.inputStream(), replace = true)
                fail("archive $i acceptée")
            } catch (e: IllegalArgumentException) {
                assertNotNull(target.getMessage(kept.id))
                assertTrue("$i", files.all().isEmpty())
            }
        }
        assertArrayEquals(jpeg, store.file(name)!!.readBytes())
    }
}
