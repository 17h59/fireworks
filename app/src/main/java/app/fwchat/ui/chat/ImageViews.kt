package app.fwchat.ui.chat

import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fwchat.data.image.ImageFileStore
import app.fwchat.domain.ImageStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

/** Décode les images à la taille affichée, hors du thread principal, avec un cache borné en octets. */
class ImageBitmaps(private val store: ImageStore, private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val permits = Semaphore(3)

    fun cached(name: String, maxSide: Int): ImageBitmap? = cache.get("$name@$maxSide")

    /** null si le fichier manque ou est illisible. */
    suspend fun load(name: String, maxSide: Int): ImageBitmap? = cached(name, maxSide) ?: permits.withPermit {
        withContext(io) {
            try {
                store.file(name)?.let { ImageFileStore.decode(it, maxSide).asImageBitmap() }
                    ?.also { cache.put("$name@$maxSide", it) }
            } catch (e: IOException) {
                null
            } catch (e: OutOfMemoryError) {
                cache.evictAll()
                null
            }
        }
    }

    companion object {
        const val THUMB_SIDE = 480
        const val FULL_SIDE = ImageFileStore.MAX_SIDE
    }
}

internal val LocalImageBitmaps = staticCompositionLocalOf<ImageBitmaps?> { null }

private sealed interface Loaded {
    data object Pending : Loaded
    data object Missing : Loaded
    class Ready(val bitmap: ImageBitmap) : Loaded
}

@Composable
private fun StoredImage(name: String, maxSide: Int, description: String?, scale: ContentScale, modifier: Modifier = Modifier) {
    val bitmaps = LocalImageBitmaps.current
    val initial = bitmaps?.cached(name, maxSide)?.let { Loaded.Ready(it) } ?: Loaded.Pending
    val state by produceState<Loaded>(initial, name, maxSide, bitmaps) {
        if (value !is Loaded.Ready) value = bitmaps?.load(name, maxSide)?.let { Loaded.Ready(it) } ?: Loaded.Missing
    }
    when (val s = state) {
        is Loaded.Ready -> Image(s.bitmap, contentDescription = description, contentScale = scale, modifier = modifier)
        Loaded.Missing -> Box(modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.BrokenImage, contentDescription = "Image indisponible")
        }
        Loaded.Pending -> Box(modifier)
    }
}

private val THUMB_SHAPE = RoundedCornerShape(12.dp)

@Composable
private fun Thumbnail(name: String, index: Int, count: Int, modifier: Modifier = Modifier) {
    StoredImage(
        name, ImageBitmaps.THUMB_SIDE, "Image ${index + 1} sur $count", ContentScale.Crop,
        modifier.clip(THUMB_SHAPE).background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

/** Images d'un message envoyé: une grande vignette, ou une grille compacte dont la dernière case annonce le reste. */
@Composable
internal fun MessageImages(names: List<String>, onOpen: (Int) -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        SpeakerMarker("Toi", Modifier.align(Alignment.TopStart))
        if (names.size == 1) {
            Thumbnail(names[0], 0, 1, Modifier.size(200.dp).clickable(onClickLabel = "Agrandir") { onOpen(0) })
            return@Box
        }
        val shown = minOf(names.size, GRID_MAX)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in (0 until shown).chunked(GRID_COLUMNS)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in row) {
                        Box(Modifier.size(88.dp).clip(THUMB_SHAPE).clickable(onClickLabel = "Agrandir") { onOpen(i) }) {
                            Thumbnail(names[i], i, names.size, Modifier.fillMaxSize())
                            val rest = names.size - shown
                            if (i == shown - 1 && rest > 0) {
                                Box(
                                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
                                        .semantics { contentDescription = "et $rest autres images" },
                                    contentAlignment = Alignment.Center,
                                ) { Text("+$rest", color = Color.White, style = MaterialTheme.typography.titleLarge) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val GRID_MAX = 6
private const val GRID_COLUMNS = 3

/** Vignettes numérotées dans l'ordre d'envoi, chacune avec sa croix. */
@Composable
internal fun RemovableImages(
    names: List<String>,
    onRemove: (String) -> Unit,
    onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 76.dp,
) {
    LazyRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        itemsIndexed(names, key = { _, name -> name }) { i, name ->
            Box(Modifier.size(size)) {
                Thumbnail(name, i, names.size, Modifier.fillMaxSize().clickable(onClickLabel = "Agrandir") { onOpen(i) })
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.8f),
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shape = CircleShape,
                    modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
                ) {
                    Text(
                        "${i + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                // Zone tactile plus grande que la pastille, dans le coin.
                Box(
                    Modifier.align(Alignment.TopEnd).size(40.dp)
                        .clickable(onClickLabel = "Retirer") { onRemove(name) }
                        .semantics { contentDescription = "Retirer l'image ${i + 1}" },
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.8f),
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        shape = CircleShape,
                        modifier = Modifier.padding(4.dp).size(22.dp),
                    ) { Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.padding(3.dp)) }
                }
            }
        }
    }
}

/** Plein écran: balayer pour changer de page, pincer ou toucher deux fois pour zoomer, retour pour fermer. */
@Composable
internal fun ImageViewer(names: List<String>, start: Int, onDismiss: () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val pager = rememberPagerState(start.coerceIn(names.indices)) { names.size }
        var zoomed by remember { mutableStateOf(false) }
        LaunchedEffect(pager.settledPage) { zoomed = false }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { names[it] }) { page ->
                ZoomableImage(
                    names[page], "Image ${page + 1} sur ${names.size}",
                    active = page == pager.settledPage,
                    onZoomed = { zoomed = it },
                )
            }
            Row(
                Modifier.fillMaxWidth().safeDrawingPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Fermer", tint = Color.White)
                }
                if (names.size > 1) {
                    Text(
                        "${pager.currentPage + 1}/${names.size}",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

private const val MAX_ZOOM = 5f

@Composable
private fun ZoomableImage(name: String, description: String, active: Boolean, onZoomed: (Boolean) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    fun set(newScale: Float, newOffset: Offset) {
        scale = newScale.coerceIn(1f, MAX_ZOOM)
        val maxX = size.width * (scale - 1) / 2
        val maxY = size.height * (scale - 1) / 2
        offset = Offset(newOffset.x.coerceIn(-maxX, maxX), newOffset.y.coerceIn(-maxY, maxY))
        onZoomed(scale > 1f)
    }
    // Page quittée: elle revient à sa taille normale.
    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }
    val transform = rememberTransformableState { zoom, pan, _ -> set(scale * zoom, offset + pan) }
    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { set(if (scale > 1f) 1f else 2.5f, Offset.Zero) }) }
            .transformable(transform, canPan = { scale > 1f }),
        contentAlignment = Alignment.Center,
    ) {
        StoredImage(
            name, ImageBitmaps.FULL_SIDE, description, ContentScale.Fit,
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        )
    }
}
