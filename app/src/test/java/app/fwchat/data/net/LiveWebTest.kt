package app.fwchat.data.net

import app.fwchat.domain.EngineEvent
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.ReasoningEffort
import app.fwchat.domain.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Vraie recherche par le modele, avec outils puis sans. Ignore sans NANOGPT_API_KEY. */
class LiveWebTest {
    private fun run(tools: Boolean) = runBlocking {
        val key = System.getenv("NANOGPT_API_KEY")
        assumeTrue("NANOGPT_API_KEY absent", !key.isNullOrBlank())
        val id = "nanogpt:" + (System.getenv("LIVE_MODEL") ?: "z-ai/glm-5.3-flash")
        val chats = FakeChatRepository()
        val settings = FakeSettings().apply {
            setApiKey(Provider.NANOGPT, key)
            setDefaultParams(GenParams(maxTokens = 6000, reasoningEffort = ReasoningEffort.LOW))
            setWebSearch(true)
        }
        val models = FakeModelRepository().apply {
            list.value = listOf(ModelInfo(id, id, 200_000, false, tools, reasoningEfforts = listOf("low", "high", "max")))
        }
        val http = OkHttpClient.Builder().readTimeout(180, TimeUnit.SECONDS).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = ChatEngineImpl(
            chats, models, settings,
            ProviderApis(mapOf(Provider.NANOGPT to NanoGptApiImpl(http, System.getenv("NANOGPT_BASE_URL") ?: "https://nano-gpt.com/api"))),
            scope, web = ExaWebTools(http),
        )
        val errors = mutableListOf<EngineEvent>()
        scope.launch { engine.events.collect { errors += it } }
        val chat = chats.addChat(modelId = id)
        engine.send(chat, "Quelle est la date de sortie de Kotlin 2.4.0 ? Vérifie sur le web et cite ta source.")
        withTimeout(180_000) { engine.generatingChats.first { it.isNotEmpty() }; engine.generatingChats.first { it.isEmpty() } }
        val m = chats.messages.values.last { it.role == Role.ASSISTANT }
        System.getenv("LIVE_REPORT")?.let {
            java.io.File(it).appendText("outils=$tools ${m.web}\n${m.promptTokens} lus, ${m.completionTokens} ecrits\n${m.content}\n\n")
        }
        assertEquals("$errors ${m.error}", MessageStatus.COMPLETE, m.status)
        assertTrue(m.web!!.sources.isNotEmpty())
        assertTrue(m.content, Regex("3 juin|June 3").containsMatchIn(m.content) && "http" in m.content)
    }

    @Test fun withTools() = run(true)
    @Test fun withoutTools() = run(false)
}
