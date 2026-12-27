package app.fwchat.data.net

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.fwchat.domain.ApiImage
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.GenParams
import app.fwchat.domain.StreamEvent
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Trois petites images envoyees a la vraie API NanoGPT: lues, et dans l'ordre. Ignore sans NANOGPT_API_KEY. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LiveNanoGptImagesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun page(word: String): File {
        val b = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        Canvas(b).apply {
            drawColor(Color.WHITE)
            drawText(word, 20f, 100f, Paint().apply { textSize = 56f; color = Color.BLACK })
        }
        return File(tmp.root, "$word.jpg").also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
    }

    @Test
    fun imagesAreReadInOrder() = runBlocking<Unit> {
        val key = System.getenv("NANOGPT_API_KEY")
        assumeTrue("NANOGPT_API_KEY absente: test live ignoré", !key.isNullOrBlank())
        val api = NanoGptApiImpl(OkHttpClient(), System.getenv("NANOGPT_BASE_URL") ?: NanoGptApiImpl.DEFAULT_BASE_URL)
        val words = listOf("TIGRE", "LAMPE", "VIOLON")
        val request = ChatRequest(
            "nanogpt:z-ai/glm-5.3-flash",
            listOf(ApiMessage("user", "Écris le mot de chaque image, dans l'ordre, séparés par des espaces. Rien d'autre.", words.map { ApiImage(page(it)) })),
            GenParams(maxTokens = 400), reasoningEffort = "low",
        )
        val events = withTimeout(120_000) { api.streamChat(key!!, request).toList() }
        val answer = events.filterIsInstance<StreamEvent.ContentDelta>().joinToString("") { it.text }.uppercase()
        println("LIVE images: $answer")
        val at = words.map { answer.indexOf(it) }
        assertTrue(answer, at.all { it >= 0 } && at == at.sorted())
    }
}
