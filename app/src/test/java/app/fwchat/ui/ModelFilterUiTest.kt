package app.fwchat.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.net.CompactModelCache
import app.fwchat.domain.ModelFilter
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelPrice
import app.fwchat.domain.Provider
import app.fwchat.domain.UncensoredNames
import app.fwchat.ui.common.ModelPickerSheet
import app.fwchat.ui.common.modelFacts
import app.fwchat.ui.common.pageModels
import app.fwchat.ui.theme.FwChatTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Filtre « non censures » et fiche d'un modele (appui long) dans le selecteur. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class ModelFilterUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private var dark = false

    private val longId = "nanogpt:xtools-at/deepseek-v4-pro-qwen3.5-9b-uncensored-heretic-extra-long-merge-v2-preview"
    private fun nano(id: String, tagged: Boolean = false, vision: Boolean = false) = ModelInfo(
        id, id.substringAfterLast('/'), 131072, vision, false, availableOnPlan = true,
        price = ModelPrice(0.1, 0.3, 0.1), inSubscription = true, taggedUncensored = tagged,
    )
    private val list = listOf(nano("nanogpt:z-ai/glm-5.3-flash", vision = true), nano(longId), nano("nanogpt:lyber/cyberseek", tagged = true))

    private fun shot(name: String) {
        val dir = System.getenv("SHOTS_DIR") ?: return
        rule.waitForIdle()
        val v = ShadowDialog.getLatestDialog().window!!.decorView
        rule.runOnIdle {
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b).apply { drawColor(Color.GRAY) })
            File(dir, "$name-${if (dark) "sombre" else "clair"}.png").also { it.parentFile!!.mkdirs() }
                .outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private var filter by mutableStateOf(ModelFilter.ALL)
    private val selected = mutableListOf<String>()
    private fun picker(models: List<ModelInfo>, provider: Provider, selectedId: String? = null) {
        rule.setContent {
            FwChatTheme(darkTheme = dark) {
                Surface {
                    ModelPickerSheet(
                        models = models, selectedId = selectedId, activeProvider = provider, providersWithKey = setOf(provider),
                        plan = null, filter = filter, onFilter = { filter = it }, onSelect = { selected += it },
                        onSwitchProvider = {}, onRefresh = { Result.success(Unit) }, onDismiss = {},
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun namesAreRecognisedWithoutObviousFalsePositives() {
        for (n in listOf(
            "qwen/qwen3.8-27b-uncensored:thinking", "heabsy/qwen4-35b-a3b-unc-fast", "huihui-ai/Qwen3-8B-abliterated",
            "mlabonne/Hermes-3-Llama-3.1-8B-lorablated", "NaniDAO/Meta-Llama-3.1-8B-Instruct-ablated-v1",
            "obliteratus/glm-5.4-obliterated", "p-e-w/gpt-oss-20b-heretic", "Goekdeniz-Guelmez/Josiefied-Qwen3-8B",
            "dphn/Dolphin-Mistral-24B-Venice-Edition", "aifeifei798/DarkIdol-Aria-4B", "Aratako/Qwen3-8B-NSFW-JP",
        )) assertTrue(n, UncensoredNames.matches(n))
        for (n in listOf(
            "z-ai/glm-5.3-flash", "deepseek-ai/DeepSeek-V3.2", "HarethahMo/qwen2.5-3B-extended-refusal",
            "huihui-ai/Qwen2.5-0.5B-Instruct-CensorTune", "yukiyounai/Jailbreak-R1", "GSAI-ML/ReFusion",
            "Moraliane/NekoMix-12B", "Grogros/dm-llama3.2-1BI-LucieFr-Al4-OWT-TV-ablation-h2d4",
            "alexnt2/Gemma4-Gutenberg-Literotica-12B", "chinna6/Qwen2.5-0.5B-Instruct-Gensyn-Swarm-soaring_whiskered_dolphin",
            "z-ai/glm-5.3-flash-cybersecurity", "GitMylo/nsfwvision-v5_qwen3.5-9b-sft", "org/function-calling-7b",
        )) assertFalse(n, UncensoredNames.matches(n))
    }

    @Test
    fun filterCombinesWithSearchAndCountsWhatItShows() {
        assertEquals(3, pageModels(list, "").total)
        assertEquals(listOf(longId, "nanogpt:lyber/cyberseek"), pageModels(list, "", filter = ModelFilter.UNCENSORED).items.map { it.id })
        assertEquals(1, pageModels(list, "", filter = ModelFilter.STANDARD).total)
        assertEquals(listOf(longId), pageModels(list, "deepseek", filter = ModelFilter.UNCENSORED).items.map { it.id })
        assertEquals(0, pageModels(list, "deepseek", filter = ModelFilter.STANDARD).total)
        val big = List(900) { nano("nanogpt:a/m$it" + if (it % 3 == 0) "-heretic" else "") }
        val page = pageModels(big, "", filter = ModelFilter.UNCENSORED)
        assertEquals(300, page.total)
        assertEquals(200, page.items.size)
    }

    @Test
    fun theUncensoredTagSurvivesTheCache() = runBlocking {
        val cache = CompactModelCache(File(tmp.root, "m.json"))
        cache.write(list)
        assertEquals(list, cache.read())
    }

    @Test
    fun chipsFilterTheList() {
        picker(list, Provider.NANOGPT)
        assertTrue(shown("glm-5.3-flash"))
        shot("selecteur-tous")
        rule.onNodeWithText("Non censurés").performClick()
        rule.waitUntil(5_000) { !shown("glm-5.3-flash") }
        rule.onNodeWithText("Non censurés").assertIsSelected()
        assertTrue(shown("cyberseek"))
        shot("selecteur-non-censures")
        rule.onNodeWithText("Standard").performClick()
        rule.waitUntil(5_000) { shown("glm-5.3-flash") && !shown("cyberseek") }
    }

    @Test
    fun anEmptyFilterSaysWhyAndLeadsBack() {
        filter = ModelFilter.UNCENSORED
        picker(listOf(model("glm-5p3")), Provider.FIREWORKS)
        rule.waitUntil(5_000) { shown("Aucun modèle signalé comme non censuré chez Fireworks.") }
        shot("selecteur-vide")
        rule.onNodeWithText("Voir tous les modèles").performClick()
        rule.waitUntil(5_000) { shown("glm-5p3") }
        assertEquals(ModelFilter.ALL, filter)
        rule.onNodeWithText("Standard").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("zzz")
        rule.waitUntil(5_000) { shown("Aucun résultat avec le filtre « Standard ».") }
    }

    @Test
    fun longPressShowsTheFullNameThenChoosesOrCopies() {
        picker(list, Provider.NANOGPT)
        val short = longId.substringAfterLast('/')
        assertEquals(
            "Voir la fiche du modèle",
            rule.onNodeWithText(short).fetchSemanticsNode().config[SemanticsActions.OnLongClick].label,
        )
        rule.onNodeWithText(short).performTouchInput { longClick() }
        rule.waitForIdle()
        assertTrue("un appui long ne choisit pas", selected.isEmpty())
        val full = rule.onNodeWithText(longId.removePrefix("nanogpt:"), useUnmergedTree = true)
        val out = mutableListOf<TextLayoutResult>()
        full.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        assertFalse(out.single().hasVisualOverflow)
        assertTrue(out.single().lineCount > 1)
        assertTrue(shown("Censure : non censuré, d'après son nom"))
        shot("fiche-modele")
        rule.onNodeWithText("Copier l'identifiant").performClick()
        rule.waitUntil(5_000) { shown("Copié") }
        val clip = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals(longId.removePrefix("nanogpt:"), clip.getItemAt(0).text.toString())
        rule.onNodeWithText("Choisir").performClick()
        rule.waitForIdle()
        assertEquals(listOf(longId), selected)
    }

    @Test
    fun aMissingSelectedModelAlsoHasADetailsDialog() {
        picker(list, Provider.NANOGPT, selectedId = "nanogpt:org/disparu")
        rule.onNodeWithText("disparu").performTouchInput { longClick() }
        rule.waitForIdle()
        assertTrue(shown("org/disparu"))
        assertTrue(shown("État : Indisponible dans la liste actuelle"))
    }

    @Test
    fun factsDependOnTheProvider() {
        fun facts(m: ModelInfo) = modelFacts(m.id, m, null).associate { it.label to it.value }
        assertEquals("inclus dans ton abonnement", facts(list[0])["Coût"])
        assertEquals("0,10 $ en entrée, 0,30 $ en sortie (par million de tokens)", facts(list[0].copy(availableOnPlan = null))["Coût"])
        assertEquals("acceptées", facts(list[0])["Images"])
        assertEquals("non censuré", facts(list[2])["Censure"])
        val fl = facts(flModel("org/x", concurrencyCost = 2))
        assertEquals(null, fl["Coût"])
        assertEquals("2", fl["Coût de concurrence"])
        assertEquals("Featherless", fl["Service"])
    }

    @Test fun darkChips() { dark = true; chipsFilterTheList() }
    @Test fun darkDetails() { dark = true; longPressShowsTheFullNameThenChoosesOrCopies() }
}
