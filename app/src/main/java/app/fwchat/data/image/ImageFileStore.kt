package app.fwchat.data.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Size
import app.fwchat.domain.ImageImportException
import app.fwchat.domain.ImageLevel
import app.fwchat.domain.ImageStore
import app.fwchat.domain.NaturalOrder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Images des messages dans un dossier privé. À l'import, l'image est décodée directement à la taille voulue (la photo
 * d'origine n'est jamais entière en mémoire) puis réencodée: orientation EXIF appliquée, métadonnées (dont le GPS)
 * perdues, transparence sur fond blanc.
 */
class ImageFileStore(
    private val context: Context,
    private val dir: File,
    /** Copies allégées pour l'envoi: recréées au besoin, le système peut les effacer. */
    private val cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val open: (Uri) -> ImageDecoder.Source = { ImageDecoder.createSource(context.contentResolver, it) },
) : ImageStore {

    override suspend fun import(uri: String): List<String> = withContext(io) {
        val source = Uri.parse(uri)
        val created = ArrayList<String>()
        try {
            val strip = stripSlices(source)
            if (strip == null) {
                created += store(decode(open(source), MAX_SIDE))
            } else {
                strip.forEach { slice ->
                    ensureActive()
                    created += store(slice())
                }
            }
            created
        } catch (e: Throwable) {
            created.forEach { File(dir, it).delete() }
            throw when (e) {
                is ImageImportException -> e
                is SecurityException -> ImageImportException("Accès à l'image refusé. Choisis-la à nouveau.", e)
                is IOException -> ImageImportException("Image illisible ou format non pris en charge.", e)
                is OutOfMemoryError -> ImageImportException("Image trop grande pour être ouverte.", e)
                else -> e
            }
        }
    }

    /**
     * Tranches d'une bande très haute, ou null pour une image ordinaire: réduite d'un bloc, une bande de webtoon
     * serait illisible. Chaque tranche recouvre un peu la précédente, pour ne pas couper une bulle sans recours.
     */
    private fun stripSlices(uri: Uri): List<() -> Bitmap>? {
        val size = headerSize(uri)
        if (size.height < size.width * STRIP_RATIO) return null
        val decoder = try {
            context.contentResolver.openInputStream(uri)?.use { BitmapRegionDecoder.newInstance(it) }
        } catch (e: IOException) {
            null // Format sans décodage par région: image d'un bloc.
        } ?: return null
        // Le décodeur par région ignore l'orientation EXIF: une bande tournée est traitée comme une image ordinaire.
        if (decoder.width != size.width || decoder.height != size.height) return null
        return sliceRanges(size.width, size.height).map { (top, bottom) ->
            {
                val options = BitmapFactory.Options().apply {
                    inSampleSize = Integer.highestOneBit((size.width / SLICE_WIDTH).coerceAtLeast(1))
                }
                val part = decoder.decodeRegion(Rect(0, top, size.width, bottom), options)
                    ?: throw IOException("tranche illisible")
                if (part.width <= SLICE_WIDTH) part else {
                    val height = (part.height.toDouble() * SLICE_WIDTH / part.width).roundToInt()
                    Bitmap.createScaledBitmap(part, SLICE_WIDTH, height, true).also { if (it !== part) part.recycle() }
                }
            }
        }
    }

    private fun headerSize(uri: Uri): Size {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        (context.contentResolver.openInputStream(uri) ?: throw IOException("source absente"))
            .use { BitmapFactory.decodeStream(it, null, bounds) }
        return Size(bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1))
    }

    /** Enregistre puis libère [bitmap]. */
    private fun store(bitmap: Bitmap): String {
        val name = "${UUID.randomUUID()}.jpg"
        try {
            val opaque = if (bitmap.hasAlpha()) onWhite(bitmap) else bitmap
            writeJpeg(opaque, QUALITY, File(dir, name))
            if (opaque !== bitmap) opaque.recycle()
        } catch (e: IOException) {
            throw ImageImportException("Impossible d'enregistrer l'image. Vérifie l'espace disponible.", e)
        } finally {
            bitmap.recycle()
        }
        return name
    }

    private fun writeJpeg(bitmap: Bitmap, quality: Int, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile("image", ".tmp", target.parentFile)
        try {
            tmp.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)) throw IOException("compression impossible")
            }
            if (!tmp.renameTo(target)) throw IOException("renommage impossible")
        } finally {
            tmp.delete()
        }
    }

    override suspend fun lighter(name: String, level: ImageLevel): File? = withContext(io) {
        val original = file(name) ?: return@withContext null
        val copy = lighterFile(name, level)
        try {
            if (!copy.isFile) {
                val bitmap = decode(original, level.maxSide)
                try {
                    writeJpeg(bitmap, level.quality, copy)
                } finally {
                    bitmap.recycle()
                }
            }
            // Une image déjà très compressée peut grossir: l'original est alors le plus léger.
            copy.takeIf { it.length() < original.length() } ?: original
        } catch (e: IOException) {
            original
        }
    }

    private fun lighterFile(name: String, level: ImageLevel) = File(cacheDir, name.removeSuffix(".jpg") + "-${level.name}.jpg")

    override suspend fun sortedByFileName(uris: List<String>): List<String> = withContext(io) {
        val names = uris.associateWith { displayName(Uri.parse(it)) ?: it }
        uris.sortedWith(compareBy(NaturalOrder) { names.getValue(it) })
    }

    private fun displayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment
    } catch (e: RuntimeException) { // Fournisseur de documents défaillant: l'ordre du nom dans l'adresse suffit.
        uri.lastPathSegment
    }

    override fun target(name: String): File? = if (ImageStore.isValidName(name)) File(dir, name) else null

    override fun file(name: String): File? = target(name)?.takeIf { it.isFile }

    override suspend fun delete(names: Collection<String>) = withContext(io) {
        names.forEach { name ->
            target(name)?.delete() ?: return@forEach
            ImageLevel.entries.forEach { lighterFile(name, it).delete() }
        }
    }

    override suspend fun deleteOrphans(used: Set<String>) = withContext(io) {
        val limit = clock() - ImageStore.ORPHAN_MIN_AGE_MS
        val orphans = dir.listFiles().orEmpty().filter { it.isFile && it.name !in used && it.lastModified() < limit }
        orphans.forEach { it.delete() }
        delete(orphans.map { it.name })
    }

    private fun onWhite(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(source, 0f, 0f, null)
        }
        return out
    }

    companion object {
        /** Grand côté maximal gardé: au-delà, les modèles réduisent eux-mêmes l'image. */
        const val MAX_SIDE = 1568
        private const val QUALITY = 85
        /** Hauteur / largeur à partir de laquelle une image est une bande à découper. */
        private const val STRIP_RATIO = 3
        private const val SLICE_WIDTH = MAX_SIDE / 2

        /** Découpe [height] en tranches de hauteur 2 x [width] au plus, avec un recouvrement d'environ 5 %. */
        internal fun sliceRanges(width: Int, height: Int): List<Pair<Int, Int>> {
            val slice = width * 2
            if (height <= slice) return listOf(0 to height)
            val step = (slice * 0.95).toInt().coerceAtLeast(1)
            val count = (height - slice + step - 1) / step + 1
            // Réparties également: pas de dernière tranche minuscule.
            return (0 until count).map { i ->
                val top = ((height - slice).toLong() * i / (count - 1)).toInt()
                top to top + slice
            }
        }

        /** Une image du stockage: petite, donc lue d'un bloc. */
        fun decode(file: File, maxSide: Int): Bitmap =
            decode(ImageDecoder.createSource(ByteBuffer.wrap(file.readBytes())), maxSide)

        /** Décode [source] à au plus [maxSide] pixels de côté, orientation EXIF appliquée. */
        fun decode(source: ImageDecoder.Source, maxSide: Int): Bitmap =
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                // Fichier incomplet (fréquent avec les captures de certains téléphones): on garde ce qui est lisible,
                // comme le font les galeries, au lieu de tout refuser.
                decoder.setOnPartialImageListener { true }
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val scale = maxSide.toDouble() / max(info.size.width, info.size.height)
                if (scale < 1) {
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
    }
}
