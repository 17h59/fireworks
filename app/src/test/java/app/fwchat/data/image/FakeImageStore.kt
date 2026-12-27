package app.fwchat.data.image

import app.fwchat.domain.ImageImportException
import app.fwchat.domain.ImageLevel
import app.fwchat.domain.ImageStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.io.File

/** Stockage d'images simplifie: l'adresse importee devient le contenu du fichier (precede de l'en-tete JPEG). */
class FakeImageStore(private val dir: File) : ImageStore {
    private var seq = 0
    /** Duree d'import par adresse (ms, temps virtuel): sert a melanger l'ordre d'arrivee. */
    var importDelay: (String) -> Long = { 0 }
    var unreadable: Set<String> = emptySet()
    var gate: CompletableDeferred<Unit>? = null
    /** Une adresse qui donne plusieurs images (bande de webtoon). */
    var slices: (String) -> Int = { 1 }
    /** Taille d'une copie allegee en fraction de l'original. */
    var ratios = mapOf(ImageLevel.LIGHT to 0.8, ImageLevel.MEDIUM to 0.6, ImageLevel.MINIMUM to 0.4)
    val lightened = mutableListOf<Pair<String, ImageLevel>>()
    var running = 0
    var maxRunning = 0

    fun nameOf(n: Int) = "00000000-0000-0000-0000-%012x.jpg".format(n)

    fun put(content: ByteArray = byteArrayOf()): String =
        nameOf(++seq).also { File(dir, it).writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + content) }

    fun put(size: Int): String = nameOf(++seq).also { File(dir, it).writeBytes(ByteArray(size) { i -> (i * 7).toByte() }) }
    fun text(name: String) = file(name)!!.readBytes().drop(2).toByteArray().decodeToString()
    fun all(): Set<String> = dir.listFiles().orEmpty().filter { ImageStore.isValidName(it.name) }.map { it.name }.toSet()

    override suspend fun import(uri: String): List<String> {
        running++
        maxRunning = maxOf(maxRunning, running)
        try {
            delay(importDelay(uri))
            gate?.await()
            if (uri in unreadable) throw ImageImportException("Image illisible ou format non pris en charge.")
            return List(slices(uri)) { put(uri.toByteArray()) }
        } finally {
            running--
        }
    }
    override suspend fun sortedByFileName(uris: List<String>) = uris.sortedWith(app.fwchat.domain.NaturalOrder)
    override fun file(name: String): File? = target(name)?.takeIf { it.isFile }
    override fun target(name: String): File? = if (ImageStore.isValidName(name)) File(dir, name) else null
    override suspend fun lighter(name: String, level: ImageLevel): File? {
        val f = file(name) ?: return null
        lightened += name to level
        val out = File(dir, "$name.$level")
        out.writeBytes(ByteArray((f.length() * ratios.getValue(level)).toInt()))
        return out
    }
    override suspend fun delete(names: Collection<String>) = names.forEach { target(it)?.delete() }
    override suspend fun deleteOrphans(used: Set<String>) = delete(all() - used)
}
