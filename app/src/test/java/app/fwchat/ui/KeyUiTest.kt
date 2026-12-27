package app.fwchat.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import app.fwchat.domain.AccountInfo
import app.fwchat.domain.AccountRepository
import app.fwchat.domain.AccountState
import app.fwchat.domain.BillingRepository
import app.fwchat.domain.BillingState
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelPrice
import app.fwchat.domain.Provider
import app.fwchat.domain.SubscriptionInfo
import app.fwchat.domain.TokenQuota
import app.fwchat.domain.detectProvider
import app.fwchat.ui.common.KeyEntry
import app.fwchat.ui.common.ModelPickerSheet
import app.fwchat.ui.common.ProviderSegments
import app.fwchat.ui.common.keyEntryHint
import app.fwchat.ui.settings.SettingsScreen
import app.fwchat.ui.settings.SettingsViewModel
import app.fwchat.ui.shell.OnboardingScreen
import app.fwchat.ui.shell.OnboardingViewModel
import app.fwchat.ui.theme.FwChatTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Ecrans de cle API (accueil, Reglages, selecteur) sur un petit telephone de 360 dp. Avec SHOTS_DIR, chaque test
 * depose aussi des captures PNG a regarder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class KeyUiTest {
    @get:Rule val rule = createComposeRule()

    private val fw = Provider.FIREWORKS
    private val fl = Provider.FEATHERLESS
    private val nano = Provider.NANOGPT
    private var dark = false

    private fun shot(name: String) {
        val dir = System.getenv("SHOTS_DIR") ?: return
        rule.waitForIdle()
        // Feuille du bas: fenetre a part, dessinee depuis sa vue racine.
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        val bitmap = if (dialog != null) {
            rule.runOnIdle {
                val v = dialog.window!!.decorView
                android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
                    .also { b -> android.graphics.Canvas(b).apply { drawColor(android.graphics.Color.GRAY) }.let(v::draw) }
            }
        } else {
            rule.onNode(isRoot()).captureToImage().asAndroidBitmap()
        }
        val file = File(dir, "$name-${if (dark) "sombre" else "clair"}.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun content(block: @Composable () -> Unit) =
        rule.setContent { FwChatTheme(darkTheme = dark) { Surface { block() } } }

    private fun field() = rule.onNode(hasSetTextAction())

    // ------------------------------------------------------------------ detection

    @Test
    fun providerIsDetectedFromTheKeyFormatOnly() {
        assertEquals(fw, detectProvider("  fw_abc "))
        assertEquals(fl, detectProvider("rc_abc"))
        assertEquals(nano, detectProvider("sk-nano-0000-1111"))
        for (k in listOf("", "fw_", "sk-abc", "sk-nano-", "FW_abc", "0b8f3c1e-1111-4222-8333-444455556666")) {
            assertNull(k, detectProvider(k))
        }
        assertFalse("saisie en cours", KeyEntry("sk-na").needsChoice)
        assertTrue(KeyEntry("sk-autre").needsChoice)
        assertNull(KeyEntry("sk-autre").provider)
        assertEquals("un format reconnu l'emporte sur un choix", fw, KeyEntry("fw_x", nano).provider)
        assertEquals("Clé NanoGPT détectée", keyEntryHint(KeyEntry("sk-nano-x"), setOf(fw)))
        assertEquals("Clé Fireworks détectée : elle remplacera l'actuelle.", keyEntryHint(KeyEntry("fw_x"), setOf(fw)))
        assertEquals("Remplacera ta clé NanoGPT actuelle.", keyEntryHint(KeyEntry("uuid", nano), setOf(nano)))
    }

    // ------------------------------------------------------------------ accueil

    private fun onboarding(settings: FakeSettingsRepo, models: FakeModelRepo): () -> Boolean {
        var done = false
        val vm = OnboardingViewModel(settings, models)
        content { OnboardingScreen(onDone = { done = true }, viewModel = vm) }
        return { done }
    }

    @Test
    fun aRecognisedKeyNeedsNoChoice() {
        val settings = FakeSettingsRepo()
        val models = FakeModelRepo().follow(settings).apply { lists[nano] = nanoModels() }
        val done = onboarding(settings, models)
        shot("accueil-vide")
        rule.onNodeWithText("Valider").assertIsNotEnabled()
        field().performTextInput("sk-nano-0000")
        rule.onNodeWithText("Clé NanoGPT détectée").assertExists()
        rule.onNodeWithText("Service non reconnu, choisis-le :").assertDoesNotExist()
        shot("accueil-detecte")
        rule.onNodeWithText("Valider").performClick()
        rule.waitUntil(5_000) { done() }
        assertEquals(listOf(nano), models.refreshed)
        assertEquals("sk-nano-0000", settings.keyOf(nano))
        assertEquals(nano, settings.current.activeProvider)
    }

    @Test
    fun anUnrecognisedKeyIsSentNowhereBeforeTheChoice() {
        val settings = FakeSettingsRepo()
        val models = FakeModelRepo().follow(settings)
        val done = onboarding(settings, models)
        field().performTextInput("cle-inconnue-123")
        rule.onNodeWithText("Service non reconnu, choisis-le :").assertExists()
        rule.onNodeWithText("Valider").assertIsNotEnabled()
        field().performImeAction()
        shot("accueil-inconnu")
        rule.waitForIdle()
        assertEquals("aucun appel reseau avant le choix", 0, models.refreshCount)
        assertFalse(settings.current.hasApiKey)

        rule.onNodeWithText("Featherless").performClick()
        rule.onNodeWithText("Valider").assertIsEnabled()
        // Changer la cle annule le choix fait pour la precedente.
        field().performTextReplacement("autre-inconnue")
        rule.onNodeWithText("Valider").assertIsNotEnabled()
        rule.onNodeWithText("Featherless").performClick()
        rule.onNodeWithText("Valider").performClick()
        rule.waitUntil(5_000) { done() }
        assertEquals("un seul service contacte", listOf(fl), models.refreshed)
        assertNull(settings.keyOf(fw))
        assertNull(settings.keyOf(nano))
    }

    // ------------------------------------------------------------------ reglages

    private fun nanoModels() = listOf(
        ModelInfo("nanogpt:z-ai/glm-5.3-flash", "GLM 5.3 Flash", 1048576, true, true, availableOnPlan = true,
            price = ModelPrice(0.1, 0.3, 0.1), reasoningEfforts = listOf("low", "high", "max"), inSubscription = true),
        ModelInfo("nanogpt:minimax/minimax-m3:thinking", "MiniMax M3", 512000, false, true, availableOnPlan = true,
            price = ModelPrice(0.3, 1.2, 0.1), inSubscription = true),
        ModelInfo("nanogpt:qwen/qwen3.8-max-prime", "Qwen 3.8 Max", 1000000, true, true, availableOnPlan = false,
            price = ModelPrice(4.0, 12.0, 0.5)),
    )

    private class Fakes {
        val billing = object : BillingRepository {
            override val state = MutableStateFlow(BillingState(monthSpendUsd = 1.23, monthlyCapUsd = 50.0))
            override suspend fun refresh() = Unit
            override suspend fun setBalance(usd: Double?) = Unit
        }
        val account = object : AccountRepository {
            override val state = MutableStateFlow(
                AccountState(
                    AccountInfo(0.0, SubscriptionInfo(true, TokenQuota(26_700_000, 60_000_000, 33_300_000, 1_798_934_400_000), null, false)),
                ),
            )
            override suspend fun refresh() = Unit
        }
    }

    private class Shown(val settings: FakeSettingsRepo, val models: FakeModelRepo, var removed: Boolean = false)

    private fun settings(vararg keys: Provider, active: Provider = keys.first()): Shown {
        val settings = FakeSettingsRepo()
        val models = FakeModelRepo().follow(settings)
        models.lists[nano] = nanoModels()
        models.lists[fw] = listOf(model("glm-5p3-flash"))
        models.lists[fl] = listOf(flModel("Qwen/Qwen3-8B"))
        models.planState.value = app.fwchat.domain.PlanInfo("Premium", 32768, 4, null)
        runBlocking {
            for (k in keys) {
                settings.setApiKey(k, "ancienne_cle_de_test_${k.name.take(4)}")
                models.refresh(k)
                settings.setDefaultModel(k, models.lists.getValue(k).first().id)
            }
            settings.setActiveProvider(active)
        }
        models.refreshCount = 0
        models.refreshed.clear()
        val shown = Shown(settings, models)
        val fakes = Fakes()
        val scope = CoroutineScope(Dispatchers.Main)
        val vm = SettingsViewModel(settings, models, FakePromptRepo(), FakeChatRepoForDrawer(), scope)
        content {
            SettingsScreen(
                billing = fakes.billing, account = fakes.account, appScope = scope,
                onBack = {}, onOpenPrompts = {}, onApiKeyRemoved = { shown.removed = true }, viewModel = vm,
            )
        }
        rule.waitForIdle()
        return shown
    }

    @Test
    fun oneKeyShowsNoSegmentsAndOnlyThatKey() {
        settings(nano)
        rule.onNodeWithContentDescription("NanoGPT, sélectionné").assertDoesNotExist()
        rule.onNodeWithText("Featherless").assertDoesNotExist()
        rule.onNodeWithText("Compte NanoGPT").assertExists()
        rule.onNodeWithText("Ajouter une clé").assertExists()
        shot("reglages-1-cle")
        rule.onNodeWithText("Exporter").performScrollTo()
        shot("reglages-1-cle-bas")
    }

    @Test
    fun threeKeysSwitchWithSegments() {
        val s = settings(fw, fl, nano)
        shot("reglages-3-cles-fireworks")
        rule.onNodeWithContentDescription("NanoGPT").performClick()
        rule.waitForIdle()
        assertEquals(nano, s.settings.current.activeProvider)
        rule.onNodeWithText("Compte NanoGPT").assertExists()
        shot("reglages-3-cles-nanogpt")
        rule.onNodeWithContentDescription("Featherless").performClick()
        rule.onNodeWithText("Compte Featherless").assertExists()
        shot("reglages-3-cles-featherless")
    }

    @Test
    fun addingAKeyActivatesItsService() {
        val s = settings(fw)
        rule.onNodeWithText("Ajouter une clé").performClick()
        field().performTextInput("sk-nano-1234")
        rule.onNodeWithText("Clé NanoGPT détectée").assertExists()
        shot("ajout-cle")
        rule.onNodeWithText("Ajouter").performClick()
        rule.waitForIdle()
        assertEquals(listOf(nano), s.models.refreshed)
        assertEquals(nano, s.settings.current.activeProvider)
        assertEquals(setOf(fw, nano), s.settings.current.providersWithKey)
        assertEquals("feuille refermee", 0, rule.onAllNodesWithText("Ajouter").fetchSemanticsNodes().size)
    }

    @Test
    fun addingAnUnrecognisedKeyContactsNobodyBeforeTheChoice() {
        val s = settings(fw)
        rule.onNodeWithText("Ajouter une clé").performClick()
        field().performTextInput("inconnue-1234")
        rule.onNodeWithText("Ajouter").assertIsNotEnabled()
        shot("ajout-cle-inconnue")
        assertEquals(0, s.models.refreshCount)
        rule.onNodeWithText("NanoGPT").performClick()
        rule.onNodeWithText("Ajouter").performClick()
        rule.waitForIdle()
        assertEquals(listOf(nano), s.models.refreshed)
    }

    @Test
    fun replacingIsAnnouncedBeforeValidation() {
        val s = settings(fw, nano)
        rule.onNodeWithText("Ajouter une clé").performClick()
        field().performTextInput("sk-nano-neuve")
        rule.onNodeWithText("Clé NanoGPT détectée : elle remplacera l'actuelle.").assertExists()
        rule.onNodeWithText("Remplacer").performClick()
        rule.waitForIdle()
        assertEquals("sk-nano-neuve", s.settings.keyOf(nano))
        assertEquals(nano, s.settings.current.activeProvider)
    }

    @Test
    fun tappingASavedKeyReplacesOrDeletesIt() {
        val s = settings(fw, nano, active = nano)
        rule.onNodeWithText("••••NANO").performClick()
        field().performTextInput("ancien-format-uuid")
        rule.onNodeWithText("Service non reconnu, choisis-le :").assertDoesNotExist()
        shot("remplacer-cle")
        rule.onNodeWithText("Remplacer").performClick()
        rule.waitForIdle()
        assertEquals("ancien-format-uuid", s.settings.keyOf(nano))

        rule.onNodeWithText("••••uuid").performClick()
        rule.onNodeWithText("Supprimer cette clé").performClick()
        rule.onNodeWithText("Fireworks deviendra actif.", substring = true).assertExists()
        rule.onNodeWithText("Supprimer").performClick()
        rule.waitForIdle()
        assertEquals(fw, s.settings.current.activeProvider)
        assertFalse(s.removed)

        rule.onNodeWithText("••••FIRE").performClick()
        rule.onNodeWithText("Supprimer cette clé").performClick()
        rule.onNodeWithText("Supprimer").performClick()
        rule.waitUntil(5_000) { s.removed }
    }

    // ------------------------------------------------------------------ selecteur et segments

    private fun picker(vararg keys: Provider) = content {
        ModelPickerSheet(
            models = nanoModels(), selectedId = nanoModels().first().id, activeProvider = nano, providersWithKey = keys.toSet(),
            plan = null, filter = app.fwchat.domain.ModelFilter.ALL, onFilter = {}, onSelect = {}, onSwitchProvider = {}, onRefresh = { Result.success(Unit) }, onDismiss = {},
        )
    }

    @Test
    fun pickerMarksIncludedAndOffPlanModels() {
        picker(fw, fl, nano)
        rule.waitUntil(5_000) { rule.onAllNodesWithText("glm-5.3-flash").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, rule.onAllNodesWithText("Inclus").fetchSemanticsNodes().size)
        rule.onNodeWithText("Hors abonnement · qwen · Contexte 1M").assertExists()
        rule.onNodeWithContentDescription("NanoGPT, sélectionné").assertExists()
        shot("selecteur-3-cles")
    }

    @Test
    fun pickerHidesSegmentsWithOneKey() {
        picker(nano)
        rule.onNodeWithContentDescription("NanoGPT, sélectionné").assertDoesNotExist()
        shot("selecteur-1-cle")
    }

    @Test
    fun threeSegmentsStayOnOneLineWithALargeFont() {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                FwChatTheme { ProviderSegments(nano, Provider.entries.toSet(), {}) }
            }
        }
        for (p in Provider.entries) {
            val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNodeWithText(p.label, useUnmergedTree = true).fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(out)
            assertEquals(p.label, 1, out.single().lineCount)
            assertFalse("${p.label} coupe", out.single().hasVisualOverflow)
        }
        shot("segments-grande-police")
    }

    // Memes ecrans en theme sombre (captures).

    @Test fun darkOnboarding() { dark = true; aRecognisedKeyNeedsNoChoice() }
    @Test fun darkOnboardingUnknown() { dark = true; anUnrecognisedKeyIsSentNowhereBeforeTheChoice() }
    @Test fun darkSettingsOneKey() { dark = true; oneKeyShowsNoSegmentsAndOnlyThatKey() }
    @Test fun darkSettingsThreeKeys() { dark = true; threeKeysSwitchWithSegments() }
    @Test fun darkAddKey() { dark = true; addingAnUnrecognisedKeyContactsNobodyBeforeTheChoice() }
    @Test fun darkPicker() { dark = true; pickerMarksIncludedAndOffPlanModels() }
}
