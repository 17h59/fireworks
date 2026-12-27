package app.fwchat.domain

import java.io.File
import java.util.UUID

/** Nombre maximal d'images par message. */
const val MAX_IMAGES_PER_MESSAGE = 50

/** Coût approximatif d'une page (1024 x 1568) en tokens, mesuré sur glm-5.3-flash. Varie selon le modèle. */
const val TOKENS_PER_IMAGE = 2_100

/** Texte qui remplace une image dans une copie de conversation. */
const val IMAGE_TEXT = "[image]"

/**
 * Images des messages: fichiers JPEG privés, immuables, désignés par leur nom (`<uuid>.jpg`). Un même fichier peut être
 * partagé par plusieurs messages (branches, forks): seul le dépôt des chats sait s'il est encore utilisé.
 */
interface ImageStore {
    /**
     * Copie l'image [uri] (redressée, réduite, sans métadonnées). Une bande très haute (webtoon) devient plusieurs
     * images, de haut en bas. Lève [ImageImportException] si elle est illisible.
     */
    suspend fun import(uri: String): List<String>
    /** [uris] dans l'ordre naturel des noms de fichiers (page2 avant page10). */
    suspend fun sortedByFileName(uris: List<String>): List<String>
    /** Fichier de l'image, ou null si le nom est invalide ou le fichier absent. */
    fun file(name: String): File?
    /** Copie allégée pour l'envoi, mise en cache; null si l'image est absente. */
    suspend fun lighter(name: String, level: ImageLevel): File?
    /** Emplacement d'une image à restaurer (sauvegarde), ou null si le nom est invalide. */
    fun target(name: String): File?
    suspend fun delete(names: Collection<String>)
    /** Supprime les images absentes de [used] et plus vieilles que [ORPHAN_MIN_AGE_MS]: un brouillon en cours est épargné. */
    suspend fun deleteOrphans(used: Set<String>)

    companion object {
        const val ORPHAN_MIN_AGE_MS = 3L * 24 * 60 * 60 * 1000
        private val NAME = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.jpg")
        /** Seuls ces noms sont acceptés (jamais de chemin venu d'une sauvegarde). */
        fun isValidName(name: String): Boolean = NAME.matches(name)
    }
}

/** Allègements successifs d'une image à l'envoi: qualité d'abord, taille ensuite. Le dernier reste lisible pour une page de BD. */
enum class ImageLevel(val maxSide: Int, val quality: Int) { LIGHT(1568, 70), MEDIUM(1400, 60), MINIMUM(1200, 50) }

/** Ce qu'un service accepte dans UNE requête, historique compris (les images repartent à chaque tour). */
data class ImageLimits(val maxCount: Int, val maxEncodedBytes: Long)

/** Limites documentées, avec une marge: 32 Mio pour NanoGPT, 10 Mo et 120 images pour Fireworks; Featherless ne dit rien. */
val Provider.imageLimits: ImageLimits
    get() = when (this) {
        Provider.NANOGPT -> ImageLimits(500, 24_000_000)
        Provider.FIREWORKS, Provider.FEATHERLESS -> ImageLimits(120, 9_000_000)
    }

/** [message] est lisible par l'utilisateur. */
class ImageImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Image à envoyer. [token] la représente dans le JSON; le contenu du fichier n'est lu qu'à l'écriture de la requête. */
class ApiImage(val file: File) {
    val token: String = "fwimage-" + UUID.randomUUID()
}

/** Texte d'un message, images comprises, pour une copie. */
fun Message.plainText(text: String = content): String =
    if (images.isEmpty()) text else (images.map { IMAGE_TEXT } + text).filter { it.isNotBlank() }.joinToString("\n")

/** Ordre « naturel »: les suites de chiffres se comparent comme des nombres (page2 < page10), sans tenir compte de la casse. */
object NaturalOrder : Comparator<String> {
    private val parts = Regex("\\d+|\\D+")

    override fun compare(a: String, b: String): Int {
        val x = parts.findAll(a.lowercase()).map { it.value }.toList()
        val y = parts.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val c = if (x[i][0].isDigit() && y[i][0].isDigit()) {
                x[i].toBigInteger().compareTo(y[i].toBigInteger())
            } else {
                x[i].compareTo(y[i])
            }
            if (c != 0) return c
        }
        return if (x.size != y.size) x.size - y.size else a.compareTo(b)
    }
}
