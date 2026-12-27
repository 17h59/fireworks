package app.fwchat.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.swipeLeft
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.image.ImageFileStore
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.ThreadItem
import app.fwchat.ui.model
import app.fwchat.ui.theme.FwChatTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Vignettes du champ de saisie, grille dans la bulle, plein ecran, modification. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ImagesUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ImageFileStore
    private lateinit var names: List<String>
    private var dark = false

    @Before
    fun setUp() {
        store = ImageFileStore(ApplicationProvider.getApplicationContext<Context>(), tmp.root, File(tmp.root, "cache"))
        names = List(30) { i -> "00000000-0000-0000-0000-%012x.jpg".format(i).also { page(i, store.target(it)!!) } }
    }

    /** Fausse page de BD: cases colorees et numero. */
    private fun page(i: Int, file: File) {
        val b = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(Color.WHITE) }
        val p = Paint()
        for (k in 0 until 6) {
            p.color = Color.HSVToColor(floatArrayOf((i * 47 + k * 25) % 360f, 0.45f, 0.9f))
            c.drawRect(20f + k % 2 * 190, 20f + k / 2 * 190, 190f + k % 2 * 190, 190f + k / 2 * 190, p)
        }
        p.color = Color.BLACK
        p.textSize = 120f
        c.drawText("${i + 1}", 140f, 340f, p)
        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }

    private fun shot(name: String, dialog: Boolean = false) {
        rule.waitForIdle()
        val dir = System.getenv("SHOTS_DIR") ?: return
        rule.runOnIdle {
            val v = if (dialog) ShadowDialog.getLatestDialog().window!!.decorView else rule.activity.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            File(dir, "$name-${if (dark) "sombre" else "clair"}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun user(id: String, text: String, images: List<String>, parent: String? = null) = Message(
        id, "c", parent, Role.USER, text, null, null, 1, 1, null, MessageStatus.COMPLETE, null, null, false, null, null, null, images,
    )
    private fun item(m: Message) = ThreadItem(m, listOf(m.id))

    private var ui by mutableStateOf(ChatUiState("c", false, loaded = true))
    private var text by mutableStateOf("")
    private val removed = mutableListOf<String>()
    private val opened = mutableListOf<Int>()
    private val edits = mutableListOf<Pair<String, List<String>>>()

    private fun screen() {
        rule.setContent {
            FwChatTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalImageBitmaps provides remember { ImageBitmaps(store, Dispatchers.Unconfined) }) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column {
                            Box(Modifier.weight(1f)) {
                                MessageList(
                                    ui, remember { mutableStateOf(emptyMap()) },
                                    MessageCallbacks(
                                        onCopy = {}, onStartEdit = {}, onCancelEdit = {}, onSaveEdit = { _, t, i -> edits += t to i },
                                        onSendEdit = { _, t, i -> edits += t to i }, onRegenerate = {}, onRetry = {}, onFork = {}, onDelete = {},
                                        onSibling = { _, _ -> }, onThinkingToggle = { _, _ -> }, onThinkingShowAll = { _, _ -> },
                                        onThinkingShrink = { _, _ -> }, onOpenImage = { _, i -> opened += i },
                                    ),
                                    rememberLazyListState(), remember { mutableStateOf(true) },
                                )
                            }
                            if (ui.editingMessageId == null) Composer(
                                text, { text = it }, ui.generating,
                                sendEnabled = (text.isNotBlank() || ui.draftImages.names.isNotEmpty()) && ui.imagesSendable,
                                onSend = {}, onStop = {}, images = ui.draftImages,
                                imageActions = if (ui.vision == true) ImageActions({}, {}) else null,
                                notes = imageNotes(ui, text.length), onRemoveImage = { removed += it },
                                onRemoveAllImages = { ui = ui.copy(draftImages = DraftImagesState()) }, onOpenImage = { opened += it },
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun state(vision: Boolean = true) = ChatUiState(
        "c", false, loaded = true, modelInfo = model("glm-5p3").copy(supportsImageInput = vision, contextLength = 200_000),
    )

    private fun bubbles(name: String) {
        ui = state().copy(
            thread = listOf(
                item(user("a", "Résume ce tome en dix lignes, page par page.", names)),
                item(user("b", "", names.take(1))),
                item(user("d", "Et celles-ci ?", names.take(4))),
            ),
        )
        screen()
        shot(name)
    }

    @Test fun bubblesLight() = bubbles("bulle-images")
    @Test fun bubblesDark() { dark = true; bubbles("bulle-images") }

    @Test
    fun gridShowsTheRestAndOpensTheRightPage() {
        ui = state().copy(thread = listOf(item(user("a", "", names))))
        screen()
        rule.onNodeWithText("+24").assertIsDisplayed()
        rule.onNodeWithContentDescription("Image 2 sur 30").performClick()
        assertEquals(listOf(1), opened)
    }

    private fun composer(name: String) {
        ui = state().copy(draftImages = DraftImagesState(names))
        text = "Résume ce tome"
        screen()
        rule.onNodeWithText("30 images").assertIsDisplayed()
        rule.onNodeWithContentDescription("Envoyer").assertIsEnabled()
        shot(name)
        rule.onNodeWithContentDescription("Retirer l'image 2").performClick()
        assertEquals(listOf(names[1]), removed)
        rule.onNodeWithText("Tout retirer").performClick()
        rule.onNodeWithText("30 images").assertDoesNotExist()
    }

    @Test fun composerLight() = composer("champ-vignettes")
    @Test fun composerDark() { dark = true; composer("champ-vignettes") }

    @Test
    fun imageButtonOffersPhotosAndFiles() {
        ui = state()
        screen()
        rule.onNodeWithContentDescription("Ajouter des images").performClick()
        rule.onNodeWithText("Photos").assertIsDisplayed()
        rule.onNodeWithText("Fichiers").assertIsDisplayed()
    }

    @Test
    fun modelWithoutVisionHidesTheButtonAndExplains() {
        ui = state(vision = false).copy(
            thread = listOf(item(user("a", "Regarde", names.take(2)))), draftImages = DraftImagesState(names.take(2)),
        )
        text = "x"
        screen()
        rule.onNodeWithContentDescription("Ajouter des images").assertDoesNotExist()
        rule.onNodeWithText(ImageNotices.NO_VISION_DRAFT).assertIsDisplayed()
        rule.onNodeWithContentDescription("Envoyer").assertIsNotEnabled()
        shot("modele-sans-vision")
        ui = ui.copy(draftImages = DraftImagesState())
        rule.onNodeWithText(ImageNotices.NO_VISION_CHAT).assertIsDisplayed()
        rule.onNodeWithContentDescription("Envoyer").assertIsEnabled()
    }

    @Test
    fun importShowsItsProgressAndContextWarning() {
        ui = state().copy(
            draftImages = DraftImagesState(names.take(20), importing = ImportProgress(12, 30)),
            modelInfo = model("glm-5p3").copy(supportsImageInput = true, contextLength = 32_768),
        )
        screen()
        rule.onNodeWithText("Ajout 12/30").assertIsDisplayed()
        rule.onNodeWithContentDescription("Envoyer").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Ajouter des images").assertIsNotEnabled()
        shot("import-en-cours")
    }

    @Test
    fun editKeepsRemainingImagesEvenWithoutText() {
        ui = state().copy(thread = listOf(item(user("a", "Lis", names.take(3)))), editingMessageId = "a")
        screen()
        rule.onNodeWithContentDescription("Retirer l'image 1").performClick()
        rule.onNode(hasSetTextAction()).performTextClearance()
        shot("modifier-images")
        rule.onNodeWithText("Envoyer et régénérer").assertIsEnabled().performClick()
        assertEquals(listOf("" to names.subList(1, 3)), edits)
        rule.onNodeWithContentDescription("Retirer l'image 1").performClick()
        rule.onNodeWithContentDescription("Retirer l'image 1").performClick()
        rule.onNodeWithText("Envoyer et régénérer").assertIsNotEnabled()
    }

    @Test
    fun viewerSwipesZoomsAndCloses() {
        var closed = false
        rule.setContent {
            FwChatTheme {
                CompositionLocalProvider(LocalImageBitmaps provides remember { ImageBitmaps(store, Dispatchers.Unconfined) }) {
                    ImageViewer(names, 2, onDismiss = { closed = true })
                }
            }
        }
        rule.onNodeWithText("3/30").assertIsDisplayed()
        shot("plein-ecran", dialog = true)
        rule.onNodeWithContentDescription("Image 3 sur 30").performTouchInput { swipeLeft() }
        rule.onNodeWithText("4/30").assertIsDisplayed()
        rule.waitForIdle()
        // Zoome: le balayage deplace l'image au lieu de changer de page; un second double appui dezoome.
        rule.onNodeWithContentDescription("Image 4 sur 30").performTouchInput { doubleClick() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Image 4 sur 30").performTouchInput { swipeLeft() }
        rule.onNodeWithText("4/30").assertIsDisplayed()
        rule.onNodeWithContentDescription("Fermer").performClick()
        assertEquals(true, closed)
    }
}
