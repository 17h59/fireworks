package app.fwchat.data.repo

import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.db.AppDatabase
import app.fwchat.data.db.inMemory
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.EditBatch
import app.fwchat.domain.EditState
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.PlannedEdit
import app.fwchat.domain.placedOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditBatchRepositoryTest {
    private val db = AppDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private var ids = 0
    private val repo = ChatRepositoryImpl(db, clock = { 1000 }, idGenerator = { "id${++ids}" })
    private lateinit var chat: String
    private lateinit var u: String
    private lateinit var a: String

    @Before
    fun seed() = runBlocking {
        chat = repo.createChat("m", null, GenParams())
        u = repo.addUserMessage(chat, null, "Elle  fume.\n\n« Là ». ").id
        a = repo.addAssistantPlaceholder(chat, u, "m").id
        repo.updateStreaming(a, "Fumée.", "pense")
        repo.finishMessage(a, MessageStatus.COMPLETE, "stop", null, 10, 5, null)
    }

    @After fun close() = db.close()

    private suspend fun edit(id: String, after: String, summary: Boolean = false): EditBatch {
        val before = if (summary) repo.getCompactions(chat).single().summary else repo.getMessage(id)!!.content
        return repo.applyEdits(chat, "r", false, listOf(PlannedEdit(id, summary, before, after))).batch!!
    }
    private suspend fun batches() = repo.observeEditBatches(chat).first()
    private suspend fun states() = batches().map { b -> b.edits.map { it.state } }

    @Test
    fun undoRestoresEveryFieldExactly() = runBlocking {
        repo.editInPlace(a, "Fumée grise.")
        val before = repo.getActivePath(chat)
        val batch = repo.applyEdits(
            chat, "sans fumée", true, before.map { PlannedEdit(it.id, false, it.content, "x") },
        ).batch!!
        assertEquals(listOf("x", "x"), repo.getActivePath(chat).map { it.content })
        assertTrue(repo.getActivePath(chat).all { it.edited })
        assertEquals("la lecture rend le meme lot", listOf(batch), batches())
        assertTrue(batch.partial && batch.messages == 2)
        assertEquals(2, repo.undoEdits(batch.edits.map { it.id }).restored)
        assertEquals("texte, marque modifie et date", before, repo.getActivePath(chat))
        assertTrue(batches().single().undone)
        assertEquals("une seule fois", 0, repo.undoEdits(batch.edits.map { it.id }).restored)
    }

    @Test
    fun oneMessageCanBeRestoredAlone() = runBlocking {
        val before = repo.getActivePath(chat)
        val batch = repo.applyEdits(chat, "r", false, before.map { PlannedEdit(it.id, false, it.content, "x") }).batch!!
        repo.undoEdits(listOf(batch.edits[1].id))
        assertEquals(listOf("x", before[1].content), repo.getActivePath(chat).map { it.content })
        assertEquals(listOf(listOf(EditState.ACTIVE, EditState.REVERTED)), states())
    }

    @Test
    fun aLaterChangeIsNeverOverwrittenSilently() = runBlocking {
        val original = repo.getMessage(a)!!.content
        val batch = edit(a, "un")
        repo.editInPlace(a, "à la main")
        assertEquals(listOf(listOf(EditState.CHANGED)), states())
        val id = batch.edits.single().id
        assertEquals(listOf(id), repo.undoEdits(listOf(id)).conflicts)
        assertEquals("à la main", repo.getMessage(a)!!.content)
        assertEquals(1, repo.undoEdits(listOf(id), force = true).restored)
        assertEquals(original, repo.getMessage(a)!!.content)
    }

    @Test
    fun batchesUndoInReverseOrder() = runBlocking {
        val original = repo.getMessage(a)!!
        val first = edit(a, "un")
        val second = edit(a, "deux")
        assertEquals("dernier lot d'abord", listOf(second.id, first.id), batches().map { it.id })
        assertEquals(1, repo.undoEdits(first.edits.map { it.id }).conflicts.size)
        repo.undoEdits(second.edits.map { it.id })
        assertEquals("un", repo.getMessage(a)!!.content)
        repo.undoEdits(first.edits.map { it.id })
        assertEquals(original, repo.getMessage(a))
    }

    @Test
    fun outdatedOrStreamingTextsAreSkipped() = runBlocking {
        val live = repo.addAssistantSibling(a, "m").id
        val result = repo.applyEdits(chat, "r", false, listOf(PlannedEdit(live, false, "", "x"), PlannedEdit(u, false, "autre", "x"), PlannedEdit("absent", false, "", "x")))
        assertNull(result.batch)
        assertEquals(3, result.skipped)
        assertTrue(batches().isEmpty())
        val other = repo.createChat("m", null, GenParams())
        val foreign = repo.addUserMessage(other, null, "t").id
        assertEquals("autre chat", 1, repo.applyEdits(chat, "r", false, listOf(PlannedEdit(foreign, false, "t", "x"))).skipped)
    }

    @Test
    fun deletionsForksAndBackups() = runBlocking {
        val batch = repo.applyEdits(chat, "r", false, repo.getActivePath(chat).map { PlannedEdit(it.id, false, it.content, "x") }).batch!!
        val fork = repo.fork(chat, a)
        assertTrue("le fork n'a pas d'historique", repo.observeEditBatches(fork).first().isEmpty())
        repo.deleteSubtree(a)
        assertEquals(listOf(u), batches().single().edits.map { it.targetId })
        assertEquals(1, repo.undoEdits(batch.edits.map { it.id }).restored)
        val json = repo.exportAll()
        assertFalse("hors sauvegarde", "sans fumée" in json || "edit_batches" in json)
        repo.importAll(json, replace = true)
        assertTrue(batches().isEmpty())
        edit(u, "y")
        repo.deleteSubtree(u)
        assertTrue("lot vide supprime", batches().isEmpty())
        val again = repo.addUserMessage(chat, null, "z").id
        edit(again, "y")
        repo.deleteChat(chat)
        assertTrue(batches().isEmpty())
    }

    @Test
    fun oldBatchesArePruned() = runBlocking {
        repeat(25) { edit(a, "v$it") }
        assertEquals(20, batches().size)
        assertEquals("v24", batches().first().edits.single().after)
    }

    private suspend fun stale() = repo.getCompactions(chat).placedOn(repo.getActivePath(chat)).single().stale

    @Test
    fun aSummaryIsStaleUnlessCorrectedToo() = runBlocking {
        repo.saveCompaction(a, CompactionKind.STORY, "Elle fume.", "m")
        val alone = edit(a, "Lit.")
        assertTrue(stale())
        repo.undoEdits(alone.edits.map { it.id })
        assertFalse("tout est revenu", stale())

        val c = repo.getCompactions(chat).single()
        val before = repo.getActivePath(chat)
        val both = repo.applyEdits(chat, "r", false, listOf(PlannedEdit(c.id, true, "Elle fume.", "Elle lit."), PlannedEdit(a, false, "Fumée.", "Lit."))).batch!!
        assertFalse(stale())
        assertEquals("Elle lit.", repo.getCompactions(chat).single().summary)
        // Un seul des deux revient: ils ne concordent plus.
        repo.undoEdits(both.edits.filter { !it.summary }.map { it.id })
        assertTrue(stale())
        repo.undoEdits(both.edits.map { it.id })
        assertEquals(c, repo.getCompactions(chat).single())
        assertEquals(before.map { it.content to it.edited }, repo.getActivePath(chat).map { it.content to it.edited })
    }

    @Test
    fun undoingWhatASummaryWasWrittenFromMakesItStale() = runBlocking {
        val batch = edit(a, "Lit.")
        repo.saveCompaction(a, CompactionKind.STORY, "Elle lit.", "m")
        assertFalse(stale())
        repo.undoEdits(batch.edits.map { it.id })
        assertTrue(stale())
    }

    @Test
    fun aSummaryAlreadyWrongStaysFlagged() = runBlocking {
        repo.saveCompaction(a, CompactionKind.STORY, "Elle fume.", "m")
        repo.editInPlace(u, "Autre chose.")
        assertTrue(stale())
        edit(repo.getCompactions(chat).single().id, "Elle lit.", summary = true)
        assertTrue(stale())
    }

    @Test
    fun aRemovedSummaryHasNothingToUndo() = runBlocking {
        repo.saveCompaction(a, CompactionKind.STORY, "S", "m")
        val batch = edit(repo.getCompactions(chat).single().id, "T", summary = true)
        repo.deleteCompaction(batch.edits.single().targetId)
        assertTrue(batches().single().undone)
        assertEquals(0, repo.undoEdits(batch.edits.map { it.id }).restored)
    }
}
