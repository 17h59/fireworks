package app.fwchat.data.repo

import app.fwchat.domain.ImageStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Archive de sauvegarde: `sauvegarde.json` puis `images/<nom>`. Les images passent en flux, une à la fois.
 * Les sauvegardes d'avant les images (simple fichier JSON) restent lisibles.
 */
internal object BackupArchive {
    private const val JSON_ENTRY = "sauvegarde.json"
    private const val IMAGE_DIR = "images/"
    /** Bien au-delà d'une image produite par l'app (moins de 2 Mo): écarte une archive piégée. */
    const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    private const val MAX_JSON_BYTES = 256L * 1024 * 1024

    /** [added] = noms des images déposées dans le stockage (celles qui y étaient déjà n'en font pas partie). */
    class Content(val json: String, val added: List<String>)

    fun write(out: OutputStream, json: String, names: Set<String>, images: ImageStore?) {
        val zip = ZipOutputStream(out.buffered())
        zip.putNextEntry(ZipEntry(JSON_ENTRY))
        zip.write(json.toByteArray())
        zip.closeEntry()
        for (name in names.sorted()) {
            val file = images?.file(name) ?: continue
            zip.putNextEntry(ZipEntry(IMAGE_DIR + name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
    }

    /** Lève [IllegalArgumentException] si l'archive est invalide; aucune image n'est alors laissée dans le stockage. */
    fun read(input: InputStream, images: ImageStore?): Content {
        val source = input.buffered()
        source.mark(4)
        val zipped = source.read() == 'P'.code && source.read() == 'K'.code
        source.reset()
        if (!zipped) return Content(source.readLimited(MAX_JSON_BYTES).toString(Charsets.UTF_8), emptyList())

        val added = ArrayList<String>()
        try {
            var json: String? = null
            val zip = ZipInputStream(source)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.removePrefix(IMAGE_DIR)
                if (entry.name == JSON_ENTRY) {
                    json = zip.readLimited(MAX_JSON_BYTES).toString(Charsets.UTF_8)
                } else if (entry.name.startsWith(IMAGE_DIR) && ImageStore.isValidName(name)) {
                    if (restore(zip, images?.target(name))) added += name
                }
                // Toute autre entrée est ignorée: aucun chemin de l'archive n'est jamais utilisé tel quel.
            }
            return Content(requireNotNull(json) { "Archive sans sauvegarde" }, added)
        } catch (e: Exception) {
            added.forEach { images?.target(it)?.delete() }
            throw if (e is ZipException) IllegalArgumentException("Archive illisible", e) else e
        }
    }

    /** true si l'image a été ajoutée. Une image déjà présente est gardée: un nom désigne toujours le même contenu. */
    private fun restore(input: InputStream, target: File?): Boolean {
        if (target == null || target.exists()) return false
        target.parentFile?.mkdirs()
        val tmp = File(target.path + ".tmp")
        try {
            val start = input.readNBytes(2)
            require(start.contentEquals(JPEG_START)) { "Image invalide dans l'archive" }
            tmp.outputStream().use { out ->
                out.write(start)
                input.copyLimited(out, MAX_IMAGE_BYTES)
            }
            if (!tmp.renameTo(target)) throw IOException("Image non enregistrée")
            return true
        } finally {
            tmp.delete()
        }
    }

    private val JPEG_START = byteArrayOf(0xFF.toByte(), 0xD8.toByte())

    private fun InputStream.readLimited(max: Long): ByteArray =
        ByteArrayOutputStream().also { copyLimited(it, max) }.toByteArray()

    private fun InputStream.copyLimited(out: OutputStream, max: Long) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = read(buffer)
            if (n < 0) return
            total += n
            require(total <= max) { "Fichier trop volumineux dans la sauvegarde" }
            out.write(buffer, 0, n)
        }
    }
}
