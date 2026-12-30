package app.fwchat.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import java.io.File

/** Captures PNG a regarder, seulement si SHOTS_DIR est defini. */
fun ComposeContentTestRule.shot(name: String, dark: Boolean = false) {
    val dir = System.getenv("SHOTS_DIR") ?: return
    waitForIdle()
    val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
    val bitmap = if (dialog != null) {
        runOnIdle {
            val v = dialog.window!!.decorView
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                .also { b -> Canvas(b).apply { drawColor(Color.GRAY) }.let(v::draw) }
        }
    } else {
        onNode(isRoot()).captureToImage().asAndroidBitmap()
    }
    val file = File(dir, "$name-${if (dark) "sombre" else "clair"}.png").also { it.parentFile!!.mkdirs() }
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
