package app.fwchat.data.net

import app.fwchat.domain.ImageLevel
import app.fwchat.domain.ImageLimits
import app.fwchat.domain.ImageStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** Fait tenir les images d'une requête dans les limites d'un service. */
object ImageBudget {
    fun encodedSize(bytes: Long): Long = (bytes + 2) / 3 * 4

    /** [level] null = originaux. [dropped] = nombre d'images retirées, les plus anciennes d'abord. */
    data class Fit(val level: ImageLevel?, val dropped: Int)

    /**
     * [sizes] donne la taille en octets des images restantes (index >= premier argument) pour un niveau d'allègement.
     * Ordre des sacrifices: qualité, puis taille, puis images les plus anciennes.
     */
    suspend fun fit(count: Int, limits: ImageLimits, sizes: suspend (from: Int, level: ImageLevel?) -> List<Long>): Fit {
        val from = (count - limits.maxCount).coerceAtLeast(0)
        var last = emptyList<Long>()
        for (level in listOf<ImageLevel?>(null) + ImageLevel.entries) {
            last = sizes(from, level).map(::encodedSize)
            if (last.sum() <= limits.maxEncodedBytes) return Fit(level, from)
        }
        var total = last.sum()
        var drop = 0
        while (total > limits.maxEncodedBytes) total -= last[drop++]
        return Fit(ImageLevel.entries.last(), from + drop)
    }
}

/** [files] suit l'ordre des images demandées; null = absente du téléphone, ou retirée car parmi les [dropped] premières. */
class ImagePlan(val files: List<File?>, val dropped: Int)

/** Applique [ImageBudget] aux fichiers; les copies allégées sont créées trois à la fois et gardées en cache. */
class ImagePlanner(private val store: ImageStore) {

    suspend fun plan(names: List<String>, limits: ImageLimits): ImagePlan {
        var files = emptyList<File?>()
        val fit = ImageBudget.fit(names.size, limits) { from, level ->
            files = List(from) { null } + filesAt(names.drop(from), level)
            files.drop(from).map { it?.length() ?: 0 }
        }
        return ImagePlan(files.mapIndexed { i, f -> if (i < fit.dropped) null else f }, fit.dropped)
    }

    /** Toutes ces images tiennent-elles dans une seule requête? */
    suspend fun fits(names: List<String>, limits: ImageLimits): Boolean = plan(names, limits).dropped == 0

    private suspend fun filesAt(names: List<String>, level: ImageLevel?): List<File?> {
        if (level == null) return names.map(store::file)
        val permits = Semaphore(PARALLELISM)
        return coroutineScope { names.map { async { permits.withPermit { store.lighter(it, level) } } }.awaitAll() }
    }

    private companion object {
        const val PARALLELISM = 3
    }
}
