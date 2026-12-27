package app.fwchat.ui.chat

import app.fwchat.data.image.FakeImageStore
import app.fwchat.data.net.ImagePlanner
import app.fwchat.domain.GenParams
import app.fwchat.domain.ImageLevel
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.ThreadItem
import app.fwchat.domain.plainText
import app.fwchat.ui.FakeModelRepo
import app.fwchat.ui.FakePromptRepo
import app.fwchat.ui.FakeSettingsRepo
import app.fwchat.ui.model
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DraftImagesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val repo = MemChatRepo()
    private val engine = RecordingEngine(mutableListOf())
    private lateinit var store: FakeImageStore
    private val notices = mutableListOf<String>()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        store = FakeImageStore(tmp.root)
    }
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun TestScope.vm(vision: Boolean? = true, draft: Boolean = false): ChatViewModel {
        val glm = model("glm-5p3")
        val models = FakeModelRepo(if (vision == null) emptyList() else listOf(glm.copy(supportsImageInput = vision))).also { it.refresh() }
        repo.chats["c"] = app.fwchat.domain.Chat("c", "T", glm.id, null, null, GenParams(), null, 1, 1)
        val vm = ChatViewModel(
            repo, FakePromptRepo(emptyList()), FakeSettingsRepo(defaultModel = glm.id), models, engine, if (draft) null else "c",
            appScope = CoroutineScope(dispatcher + SupervisorJob()), imageStore = store, planner = ImagePlanner(store),
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.events.collect { if (it is ChatUiEvent.Notice) notices += it.message }
        }
        advanceUntilIdle()
        return vm
    }

    private val ChatViewModel.names get() = images!!.state.value.names
    private fun texts(names: List<String>) = names.map(store::text)

    @Test
    fun picksKeepTheirOrderWhateverFinishesFirst() = runTest(dispatcher) {
        val vm = vm()
        store.importDelay = { (100 - it.drop(1).toInt()) * 10L }
        val first = List(20) { "p$it" }
        vm.images!!.add(first, sortByName = false)
        advanceUntilIdle()
        assertEquals(first, texts(vm.names))
        assertEquals(3, store.maxRunning)
        // Un second choix s'ajoute a la suite; depuis les fichiers, dans l'ordre naturel des noms.
        vm.images!!.add(listOf("p30", "p9", "p21"), sortByName = true)
        advanceUntilIdle()
        assertEquals(first + listOf("p9", "p21", "p30"), texts(vm.names))
        assertTrue(vm.send(""))
        assertEquals(first + listOf("p9", "p21", "p30"), texts(engine.sentImages.single()))
        assertTrue(vm.names.isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun atMostFiftyImagesIncludingSlices() = runTest(dispatcher) {
        val vm = vm()
        vm.images!!.add(List(60) { "p$it" }, sortByName = false)
        advanceUntilIdle()
        assertEquals(50, vm.names.size)
        assertEquals(1, notices.size)
        vm.images!!.add(listOf("x"), sortByName = false)
        advanceUntilIdle()
        assertEquals(50, vm.names.size)
        assertEquals(2, notices.size)
        vm.images!!.clear()
        store.slices = { 30 }
        vm.images!!.add(listOf("a", "b"), sortByName = false)
        advanceUntilIdle()
        assertEquals(List(30) { "a" } + List(20) { "b" }, texts(vm.names))
        assertEquals(3, notices.size)
    }

    @Test
    fun unreadableImagesAreReportedAndTheOthersKept() = runTest(dispatcher) {
        val vm = vm()
        store.unreadable = setOf("b")
        vm.images!!.add(listOf("a", "b", "c"), sortByName = false)
        advanceUntilIdle()
        assertEquals(listOf("a", "c"), texts(vm.names))
        assertEquals("1 image(s) illisible(s) sur 3, non ajoutée(s).", notices.single())
        vm.images!!.add(listOf("b"), sortByName = false)
        advanceUntilIdle()
        assertEquals("Image illisible ou format non pris en charge.", notices.last())
    }

    @Test
    fun cancelledImportAddsNothingAndLeavesNoFile() = runTest(dispatcher) {
        val vm = vm()
        vm.images!!.add(listOf("a"), sortByName = false)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        store.importDelay = { if (it == "b") 0 else 1000 }
        vm.images!!.add(listOf("b", "c", "d"), sortByName = false)
        testScheduler.advanceTimeBy(500)
        assertEquals(ImportProgress(1, 3), vm.images!!.state.value.importing)
        assertFalse(vm.send("x"))
        store.gate = gate
        vm.images!!.cancelImport()
        advanceUntilIdle()
        assertNull(vm.images!!.state.value.importing)
        assertEquals(listOf("a"), texts(vm.names))
        assertEquals(vm.names.toSet(), store.all())
    }

    @Test
    fun modelWithoutVisionBlocksTheSendButKeepsTheImages() = runTest(dispatcher) {
        val vm = vm(vision = false)
        vm.images!!.add(listOf("a"), sortByName = false)
        advanceUntilIdle()
        assertFalse(vm.state.value.imagesSendable)
        assertEquals(listOf(ComposerNote(ImageNotices.NO_VISION_DRAFT, warning = true)), imageNotes(vm.state.value, 0))
        assertFalse(vm.send("x"))
        assertEquals(1, vm.names.size)
        assertTrue(engine.sent.isEmpty())
        vm.images!!.clear()
        assertTrue(vm.send("x"))
    }

    @Test
    fun unknownModelDoesNotBlock() = runTest(dispatcher) {
        val vm = vm(vision = null)
        vm.images!!.add(listOf("a"), sortByName = false)
        advanceUntilIdle()
        assertTrue(vm.state.value.imagesSendable)
        assertTrue(vm.send(""))
        assertEquals(1, engine.sentImages.single().size)
    }

    @Test
    fun imagesTooHeavyForOneRequestAreRefusedBeforeSending() = runTest(dispatcher) {
        val vm = vm()
        store.ratios = ImageLevel.entries.associateWith { 1.0 }
        val names = List(8) { store.put(1_000_000) }
        vm.images!!.restore(names)
        advanceUntilIdle()
        assertTrue(vm.images!!.state.value.tooHeavy)
        assertFalse(vm.send("x"))
        assertEquals(ImageNotices.TOO_HEAVY, notices.single())
        repeat(2) { vm.images!!.remove(names[it]) }
        advanceUntilIdle()
        assertTrue(vm.send("x"))
        assertEquals(names.drop(2), engine.sentImages.single())
    }

    @Test
    fun draftKeepsItsImagesWhenTheChatCannotBeCreated() = runTest(dispatcher) {
        val vm = vm(draft = true)
        vm.images!!.add(listOf("a"), sortByName = false)
        advanceUntilIdle()
        repo.createFailure = IllegalStateException("base")
        assertTrue(vm.send(""))
        advanceUntilIdle()
        assertEquals(1, vm.names.size)
        repo.createFailure = null
        assertTrue(vm.send(""))
        advanceUntilIdle()
        assertTrue(vm.names.isEmpty())
        assertEquals(1, engine.sentImages.single().size)
    }

    @Test
    fun restoreIgnoresMissingFiles() = runTest(dispatcher) {
        val vm = vm()
        val a = store.put()
        vm.images!!.restore(listOf(store.nameOf(99), a, "../x"))
        assertEquals(listOf(a), vm.names)
    }

    @Test
    fun editsCarryTheirImages() = runTest(dispatcher) {
        val vm = vm()
        val u = repo.addMessage("c", null, Role.USER, "x")
        vm.sendEdit(u.id, "", listOf("i1"))
        vm.sendEdit(u.id, "", emptyList())
        assertEquals(listOf<List<String>?>(listOf("i1")), engine.resentImages)
        vm.saveEdit(u.id, "", listOf("i2"))
        advanceUntilIdle()
        assertEquals(listOf("i2"), repo.getMessage(u.id)!!.images)
    }

    @Test
    fun notesAreDiscreetAndRelevant() = runTest(dispatcher) {
        val message = vm().run { repo.addMessage("c", null, Role.USER, "x") }.copy(images = List(30) { "i$it" })
        val info = model("glm-5p3").copy(contextLength = 32_768, supportsImageInput = true)
        val ui = ChatUiState("c", false, modelInfo = info, thread = listOf(ThreadItem(message, listOf(message.id))))
        assertTrue(imageNotes(ui, 0).isEmpty())
        assertEquals(ImageNotices.NO_VISION_CHAT, imageNotes(ui.copy(modelInfo = info.copy(supportsImageInput = false)), 0).single().text)
        assertEquals(ImageNotices.dropped(4), imageNotes(ui.copy(droppedImages = 4), 0).single().text)
        val withDraft = ui.copy(draftImages = DraftImagesState(listOf("a")))
        val warning = imageNotes(withDraft, 0).single()
        assertFalse(warning.warning)
        assertTrue(warning.text, warning.text.contains("risque de refuser"))
        assertTrue(withDraft.imagesSendable)
        assertTrue(imageNotes(withDraft.copy(modelInfo = info.copy(contextLength = 200_000)), 0).isEmpty())
        assertNull(ImageNotices.context(30, 0, 0))
    }

    @Test
    fun copiesMentionImages() = runTest(dispatcher) {
        val m = vm().run { repo.addMessage("c", null, Role.USER, "Lis", MessageStatus.COMPLETE) }.copy(images = listOf("a", "b"))
        assertEquals("[image]\n[image]\nLis", m.plainText())
        assertEquals("[image]", m.copy(content = "", images = listOf("a")).plainText())
        assertTrue(ConversationFormatter.format("T", null, null, listOf(m)).contains("Toi :\n[image]\n[image]\nLis"))
        assertEquals(ErrorKind.NO_IMAGE_INPUT, ErrorKinds.classify("Ce modèle n'accepte pas les images. Choisis"))
    }
}
