package app.fwchat.data.net

import app.fwchat.domain.AsideAsk
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.ReasoningEffort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Question a part en plein jeu de role: le modele doit sortir de son personnage. Ignore sans NANOGPT_API_KEY. */
class LiveAsideTest {
    @Test
    fun answersOutOfCharacter() = runBlocking {
        val key = System.getenv("NANOGPT_API_KEY")
        assumeTrue("NANOGPT_API_KEY absent", !key.isNullOrBlank())
        val id = "nanogpt:" + (System.getenv("LIVE_MODEL") ?: "z-ai/glm-5.3-flash")
        val chats = FakeChatRepository()
        val engine = ChatEngineImpl(
            chats,
            FakeModelRepository().apply { list.value = listOf(ModelInfo(id, id, 200_000, false, true, reasoningEfforts = listOf("low", "high", "max"))) },
            FakeSettings().apply { setApiKey(Provider.NANOGPT, key); setDefaultParams(GenParams(maxTokens = 3000, reasoningEffort = ReasoningEffort.LOW)) },
            ProviderApis(
                mapOf(
                    Provider.NANOGPT to NanoGptApiImpl(
                        OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS).build(), System.getenv("NANOGPT_BASE_URL") ?: "https://nano-gpt.com/api",
                    ),
                ),
            ),
            CoroutineScope(Dispatchers.Default),
        )
        val chat = chats.addChat(modelId = id, systemPrompt = "Tu es Barbegrise, un pirate bourru. Tu ne sors jamais de ton rôle et tu commences chaque réponse par « Arrr ».")
        val user = chats.addUserMessage(chat, null, "Capitaine, où est caché le coffre ?", emptyList())
        val reply = chats.addAssistantPlaceholder(chat, user.id, id)
        chats.updateStreaming(reply.id, "Arrr ! Sous le vieux moulin de Kerval, moussaillon. Mais seule Mira connaît la combinaison : 4-1-7.", null)
        chats.finishMessage(reply.id, MessageStatus.COMPLETE, "stop", null, null, null, null)
        val result = engine.aside(AsideAsk(chat, id, null, emptyList(), "Rappelle-moi la combinaison et qui la connaît, en une phrase.")).last()
        System.getenv("LIVE_REPORT")?.let { java.io.File(it).appendText("aside: ${result.text.content} ${result.error}\n") }
        assertEquals(null, result.error)
        assertTrue(result.text.content, "417" in result.text.content.replace(Regex("[^0-9]"), "") && "Mira" in result.text.content)
        assertTrue(result.text.content, !result.text.content.contains("Arrr", ignoreCase = true))
    }
}
