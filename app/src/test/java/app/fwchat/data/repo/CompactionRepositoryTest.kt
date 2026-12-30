package app.fwchat.data.repo

import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.db.AppDatabase
import app.fwchat.data.db.inMemory
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.placedOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompactionRepositoryTest {
    private val db = AppDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private var ids = 0
    private val repo = ChatRepositoryImpl(db, clock = { 1000 }, idGenerator = { "id${++ids}" })

    @After fun close() = db.close()

    /** Chat de [turns] echanges; renvoie son id et les ids du chemin. */
    private suspend fun chat(turns: Int = 4): Pair<String, List<String>> {
        val id = repo.createChat("m", null, GenParams())
        var parent: String? = null
        repeat(turns) {
            val u = repo.addUserMessage(id, parent, "u$it")
            val a = repo.addAssistantPlaceholder(id, u.id, "m")
            repo.updateStreaming(a.id, "a$it", null)
            repo.finishMessage(a.id, MessageStatus.COMPLETE, "stop", null, 10, 5, null)
            parent = a.id
        }
        return id to repo.getActivePath(id).map { it.id }
    }

    private suspend fun placed(chatId: String) = repo.getCompactions(chatId).placedOn(repo.getActivePath(chatId))

    @Test
    fun savedReadEditedAndUndone() = runBlocking {
        val (chat, path) = chat()
        val c = repo.saveCompaction(path[3], CompactionKind.STORY, "S1", "m")
        assertEquals(listOf(c), repo.observeCompactions(chat).first())
        repo.editCompaction(c.id, "S2")
        assertEquals("S2", repo.getCompactions(chat).single().summary)
        val again = repo.saveCompaction(path[3], CompactionKind.DISCUSSION, "S3", "m")
        assertEquals("meme ancre: remplace", listOf(again), repo.getCompactions(chat))
        repo.deleteCompaction(again.id)
        assertTrue(repo.getCompactions(chat).isEmpty())
        assertEquals("messages intacts", path, repo.getActivePath(chat).map { it.id })
    }

    @Test
    fun followsForksBranchesAndDeletions() = runBlocking {
        val (chat, path) = chat()
        repo.saveCompaction(path[3], CompactionKind.STORY, "S", "m")
        val fork = repo.fork(chat, path[5])
        val inFork = placed(fork).single()
        assertEquals(3, inFork.anchorIndex)
        assertEquals("S", inFork.compaction.summary)
        assertFalse(inFork.stale)
        assertTrue("fork avant l'ancre", repo.getCompactions(repo.fork(chat, path[1])).isEmpty())

        // Autre branche avant l'ancre: le resume ne s'applique plus, et revient avec la branche.
        repo.editUserAsBranch(path[2], "autre")
        assertTrue(placed(chat).isEmpty())
        repo.selectSibling(path[2])
        assertEquals(1, placed(chat).size)

        repo.deleteSubtree(path[2])
        assertTrue(repo.getCompactions(chat).isEmpty())
        assertEquals("le fork garde le sien", 1, repo.getCompactions(fork).size)
        repo.deleteChat(fork)
        assertTrue(repo.getCompactions(fork).isEmpty())
    }

    @Test
    fun anInPlaceEditMakesItStale() = runBlocking {
        val (chat, path) = chat()
        val c = repo.saveCompaction(path[3], CompactionKind.STORY, "S", "m")
        repo.editInPlace(path[6], "apres")
        assertFalse(placed(chat).single().stale)
        repo.editInPlace(path[1], "avant")
        assertTrue(placed(chat).single().stale)
        assertTrue("aussi dans un fork", placed(repo.fork(chat, path[7])).single().stale)
        repo.editCompaction(c.id, "S corrige")
        assertFalse(placed(chat).single().stale)
    }

    @Test
    fun backupKeepsSummariesAndOldBackupsStillImport() = runBlocking {
        val (chat, path) = chat()
        val c = repo.saveCompaction(path[3], CompactionKind.STORY, "S", "m")
        val json = repo.exportAll()
        repo.importAll(json, replace = true)
        assertEquals(listOf(c), repo.getCompactions(chat))
        val old = Regex(",?\\s*\"compactions\":\\s*\\[.*?\\]", RegexOption.DOT_MATCHES_ALL).replace(json, "")
        assertFalse("compactions" in old)
        repo.importAll(old, replace = true)
        assertEquals(path, repo.getActivePath(chat).map { it.id })
        assertTrue(repo.getCompactions(chat).isEmpty())
    }
}
