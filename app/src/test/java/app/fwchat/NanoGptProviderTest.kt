package app.fwchat

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.fwchat.data.net.AccountRepositoryImpl
import app.fwchat.data.net.FakeChatApi
import app.fwchat.data.net.FakeSettings
import app.fwchat.data.net.InMemoryModelCache
import app.fwchat.data.net.InMemorySecretStore
import app.fwchat.data.net.ModelRepositoryImpl
import app.fwchat.data.prefs.SettingsRepositoryImpl
import app.fwchat.domain.AccountInfo
import app.fwchat.domain.ChatApi
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelPrice
import app.fwchat.domain.PromptFamily
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.ReasoningEffort
import app.fwchat.domain.SubscriptionInfo
import app.fwchat.domain.TokenQuota
import app.fwchat.domain.costDescription
import app.fwchat.domain.costLabel
import app.fwchat.domain.costTier
import app.fwchat.domain.shortModelName
import app.fwchat.ui.common.GenParamsLogic
import app.fwchat.ui.common.modelSubtitle
import app.fwchat.ui.common.modelWarning
import app.fwchat.ui.common.offPlanLabel
import app.fwchat.ui.common.pageModels
import app.fwchat.ui.settings.formatTokens
import app.fwchat.ui.settings.quotaSummary
import app.fwchat.ui.shell.pickDefaultModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset

/** NanoGPT comme troisieme fournisseur: ids, abonnement, prix, modele par defaut, compte. */
class NanoGptProviderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun nano(id: String, included: Boolean = true, onPlan: Boolean? = null, price: Double = 1.0, efforts: List<String>? = null) =
        ModelInfo(
            "nanogpt:$id", id.substringAfterLast('/'), 4096, false, false, availableOnPlan = onPlan,
            price = ModelPrice(price, price, price), reasoningEfforts = efforts, inSubscription = included,
        )

    private val subOnly = SubscriptionInfo(true, null, null, paidUsageAllowed = false)

    private class NanoApi(val fake: FakeChatApi = FakeChatApi(Provider.NANOGPT)) : ChatApi by fake {
        var account: () -> AccountInfo? = { null }
        override suspend fun account(apiKey: String): AccountInfo? = account()
    }

    private fun repo(api: NanoApi, settings: FakeSettings, cache: InMemoryModelCache = InMemoryModelCache()) = ModelRepositoryImpl(
        ProviderApis(mapOf(Provider.NANOGPT to api)), settings, mapOf(Provider.NANOGPT to cache),
    )

    private suspend fun nanoSettings() = FakeSettings(key = null).apply {
        setApiKey(Provider.NANOGPT, "sk-nano-x"); setActiveProvider(Provider.NANOGPT)
    }

    @Test
    fun idsNeverMixProviders() {
        assertEquals(Provider.NANOGPT, Provider.fromModelId("nanogpt:z-ai/glm-5.3-flash"))
        assertEquals(Provider.FEATHERLESS, Provider.fromModelId("z-ai/glm-5.3-flash"))
        assertEquals(Provider.FIREWORKS, Provider.fromModelId("accounts/fireworks/models/glm-5p3"))
        assertEquals("gemma-x:thinking", shortModelName("nanogpt:gemma-x:thinking"))
        assertEquals("glm-5p3", shortModelName("accounts/fireworks/models/glm-5p3"))
        assertEquals(PromptFamily.OTHER, PromptFamily.fromModelId("nanogpt:mistral/x"))
    }

    @Test
    fun thePrefixIsNeitherSearchableNorShown() {
        val list = listOf(nano("z-ai/glm-5.3"), nano("nvidia/nemotron-nano"))
        assertEquals(listOf("nemotron-nano"), pageModels(list, "nano").items.map { it.shortId })
        assertEquals("z-ai · Contexte 4k", modelSubtitle(list[0], null))
        assertEquals("Contexte 4k", modelSubtitle(nano("seul"), null))
    }

    @Test
    fun subscriptionOnlyAccountPutsIncludedFirstAndOffPlanLast() = runTest {
        val api = NanoApi().apply {
            fake.models = listOf(nano("a/paid", included = false), nano("z/inc"), nano("b/inc2"))
            account = { AccountInfo(0.0, subOnly) }
        }
        val repo = repo(api, nanoSettings())
        assertTrue(repo.refresh().isSuccess)
        val list = repo.models.first()
        assertEquals(listOf("inc", "inc2", "paid"), list.map { it.shortId })
        assertEquals(listOf(true, true, false), list.map { it.availableOnPlan })
        assertEquals("Inclus", costLabel(list[0]))
        assertEquals("Inclus dans ton abonnement", costDescription(list[0]))
        assertEquals("$$", costLabel(list[2]))
        assertEquals("Hors abonnement", offPlanLabel(list[2]))
        assertTrue(modelWarning(list[2])!!.contains("hors de ton abonnement NanoGPT"))
        assertNull(modelWarning(list[0]))

        // Compte illisible ensuite: on garde ce qu'on savait.
        api.account = { throw FireworksException.Http(500, "") }
        assertTrue(repo.refresh().isSuccess)
        assertEquals(listOf(true, true, false), repo.models.first().map { it.availableOnPlan })
    }

    @Test
    fun payAsYouGoOrUnknownAccountNeverWarns() = runTest {
        for (sub in listOf(null, SubscriptionInfo(false, null, null, true))) {
            val api = NanoApi().apply {
                fake.models = listOf(nano("a/paid", included = false), nano("z/inc"))
                account = { AccountInfo(5.0, sub) }
            }
            val repo = repo(api, nanoSettings())
            repo.refresh()
            assertTrue(repo.models.first().all { it.availableOnPlan == null && modelWarning(it) == null })
        }
    }

    @Test
    fun refusedKeyFailsTheRefreshEvenThoughTheListIsPublic() = runTest {
        val api = NanoApi().apply { fake.models = listOf(nano("a")); account = { throw FireworksException.Unauthorized("x") } }
        assertTrue(repo(api, nanoSettings()).refresh().exceptionOrNull() is FireworksException.Unauthorized)
        assertEquals(0, api.fake.listCalls)
    }

    @Test
    fun defaultModelIsAlwaysAnIncludedOne() {
        val paid = nano("a/cheap", included = false, onPlan = false, price = 0.01)
        assertEquals("nanogpt:z-ai/glm-5.3-flash", pickDefaultModel(listOf(paid, nano("x/y"), nano("z-ai/glm-5.3-flash")), Provider.NANOGPT))
        assertEquals("nanogpt:x/y", pickDefaultModel(listOf(paid, nano("x/big", price = 9.0), nano("x/y", price = 0.5)), Provider.NANOGPT))
        assertEquals(paid.id, pickDefaultModel(listOf(paid), Provider.NANOGPT))
        assertNull(pickDefaultModel(emptyList(), Provider.NANOGPT))
    }

    @Test
    fun pricesComeFromTheApiAndFireworksTableIsUntouched() {
        assertEquals(1, costTier(nano("x", price = 0.1)))
        assertEquals(4, costTier(nano("x", price = 20.0)))
        assertNull("jamais la table Fireworks pour un id NanoGPT", costTier("nanogpt:glm-5p3"))
        assertNull(costTier("zai-org/glm-5p3"))
        assertEquals(costTier("accounts/fireworks/models/glm-5p3"), costTier(ui("accounts/fireworks/models/glm-5p3")))
        assertEquals(3, costTier("accounts/fireworks/models/glm-5p3")?.coerceAtLeast(3))
    }

    private fun ui(id: String) = ModelInfo(id, id, 0, false, false)

    @Test
    fun reasoningOptionsFollowTheModel() {
        val id = "nanogpt:a/b"
        assertFalse(ReasoningEffort.NONE in GenParamsLogic.reasoningOptions(id, listOf("low", "high")))
        assertFalse(ReasoningEffort.NONE in GenParamsLogic.reasoningOptions(id, null))
        assertTrue(ReasoningEffort.NONE in GenParamsLogic.reasoningOptions(id, listOf("none", "high")))
        assertNull(GenParamsLogic.featherlessReasoningHint(id))
        fun hint(e: ReasoningEffort, l: List<String>?) = GenParamsLogic.nanoGptReasoningHint(GenParams(reasoningEffort = e), id, l)
        assertEquals("Ce modèle n'a pas ce niveau : « Élevé » sera utilisé.", hint(ReasoningEffort.LOW, listOf("none", "high")))
        assertTrue(hint(ReasoningEffort.HIGH, emptyList())!!.contains("ignoré"))
        assertNull(hint(ReasoningEffort.HIGH, listOf("high")))
        assertNull(GenParamsLogic.nanoGptReasoningHint(GenParams(reasoningEffort = ReasoningEffort.LOW), "a/b", listOf("high")))
    }

    @Test
    fun keysAndDefaultsArePersistedSeparately() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stores = Provider.entries.associateWith { InMemorySecretStore() }
        val prefs = PreferenceDataStoreFactory.create(scope = scope) { tmp.root.resolve("s.preferences_pb") }
        val repo = SettingsRepositoryImpl(prefs, stores)
        repo.setApiKey(Provider.FIREWORKS, "fw_1")
        repo.setDefaultModel(Provider.FIREWORKS, "accounts/x")
        repo.setApiKey(Provider.NANOGPT, "sk-nano-1")
        repo.setDefaultModel(Provider.NANOGPT, "nanogpt:a/b")
        assertEquals("fw_1", repo.apiKey(Provider.FIREWORKS))
        assertNull(stores.getValue(Provider.FEATHERLESS).value)
        repo.setActiveProvider(Provider.NANOGPT)
        assertEquals("nanogpt:a/b", repo.settings.first().defaultModelId)
        repo.setApiKey(Provider.NANOGPT, null)
        val s = repo.settings.first()
        assertEquals(Provider.FIREWORKS, s.activeProvider)
        assertEquals("accounts/x", s.defaultModelId)
        scope.cancel()
    }

    @Test
    fun accountRepositoryForgetsThePreviousKeysNumbers() = runTest {
        val settings = nanoSettings()
        val api = NanoApi().apply { account = { AccountInfo(3.0, subOnly) } }
        val repo = AccountRepositoryImpl(api, settings)
        repo.refresh()
        assertEquals(3.0, repo.state.value.account!!.balanceUsd!!, 0.0)
        api.account = { throw FireworksException.Http(500, "") }
        repo.refresh()
        assertEquals("panne: derniers chiffres gardes", 3.0, repo.state.value.account!!.balanceUsd!!, 0.0)
        assertTrue(repo.state.value.error is FireworksException.Http)
        settings.setApiKey(Provider.NANOGPT, "sk-nano-autre")
        repo.refresh()
        assertNull(repo.state.value.account)
        assertFalse(repo.state.value.loading)
    }

    @Test
    fun quotaTextSaysUnknownInsteadOfInventing() {
        val nb = Regex("[\\u00a0\\u202f]")
        fun s(q: TokenQuota) = quotaSummary(q, ZoneOffset.UTC).replace(nb, " ")
        assertEquals(
            "26,7 M utilisés sur 60 M · reste 33,3 M · remise à zéro le 3 janv.",
            s(TokenQuota(26_700_000, 60_000_000, 33_300_000, 1_798_934_400_000)),
        )
        assertEquals("Utilisation inconnue sur 60 M", s(TokenQuota(null, 60_000_000, null, null)))
        assertEquals("950", formatTokens(950))
        assertEquals("1,5 k", formatTokens(1500))
        assertEquals("1 M", formatTokens(999_999))
    }
}
