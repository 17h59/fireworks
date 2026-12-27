package app.fwchat.ui.chat

import androidx.compose.runtime.Immutable
import app.fwchat.data.net.ImagePlanner
import app.fwchat.domain.ImageImportException
import app.fwchat.domain.ImageStore
import app.fwchat.domain.MAX_IMAGES_PER_MESSAGE
import app.fwchat.domain.Provider
import app.fwchat.domain.TOKENS_PER_IMAGE
import app.fwchat.domain.imageLimits
import app.fwchat.ui.common.formatInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Immutable
data class ImportProgress(val done: Int, val total: Int)

/** Images jointes au message en cours de rédaction, dans l'ordre d'envoi. */
@Immutable
data class DraftImagesState(
    val names: List<String> = emptyList(),
    val importing: ImportProgress? = null,
    /** Vérification en cours: les images tiennent-elles dans une requête? */
    val checking: Boolean = false,
    /** Trop lourdes, même allégées, pour partir en une fois. */
    val tooHeavy: Boolean = false,
) {
    val busy: Boolean get() = importing != null || checking
}

/** Import, ordre et poids des images du brouillon. Appelé depuis le thread principal. */
class DraftImages(
    private val store: ImageStore,
    private val planner: ImagePlanner,
    private val scope: CoroutineScope,
    /** Fournisseur du modèle courant: les limites en dépendent. */
    provider: Flow<Provider?>,
    private val notice: (String) -> Unit,
) {
    private val _state = MutableStateFlow(DraftImagesState())
    val state: StateFlow<DraftImagesState> = _state.asStateFlow()
    private var importJob: Job? = null

    init {
        scope.launch {
            combine(state.map { it.names }.distinctUntilChanged(), provider.distinctUntilChanged()) { n, p -> n to p }
                .collectLatest { (names, provider) ->
                    if (names.isEmpty() || provider == null) {
                        _state.update { it.copy(checking = false, tooHeavy = false) }
                        return@collectLatest
                    }
                    _state.update { it.copy(checking = true) }
                    val fits = try {
                        planner.fits(names, provider.imageLimits)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        true // Le moteur refera le calcul à l'envoi.
                    }
                    _state.update { it.copy(checking = false, tooHeavy = !fits) }
                }
        }
    }

    /** Ajoute [uris] à la suite, dans leur ordre (ou celui des noms de fichiers: [sortByName]). */
    fun add(uris: List<String>, sortByName: Boolean) {
        if (uris.isEmpty() || _state.value.importing != null) return
        val room = MAX_IMAGES_PER_MESSAGE - _state.value.names.size
        if (room <= 0) {
            notice(LIMIT_NOTICE)
            return
        }
        _state.update { it.copy(importing = ImportProgress(0, minOf(uris.size, room))) }
        importJob = scope.launch {
            try {
                val chosen = (if (sortByName) store.sortedByFileName(uris) else uris).take(room)
                val results = importAll(chosen)
                val imported = results.flatMap { it.getOrDefault(emptyList()) }
                val kept = imported.take(room)
                _state.update { it.copy(names = it.names + kept) }
                store.delete(imported.drop(room))
                val failures = results.mapNotNull { it.exceptionOrNull() }
                when {
                    failures.size == 1 && results.size == 1 -> notice(failures[0].message ?: UNREADABLE)
                    failures.isNotEmpty() -> notice("${failures.size} image(s) illisible(s) sur ${results.size}, non ajoutée(s).")
                    uris.size > room || imported.size > room -> notice(LIMIT_NOTICE)
                }
            } finally {
                _state.update { it.copy(importing = null) }
            }
        }
    }

    /** Trois à la fois; le résultat garde l'ordre de [uris]. Annulé: les fichiers déjà créés sont supprimés. */
    private suspend fun importAll(uris: List<String>): List<Result<List<String>>> {
        val permits = Semaphore(PARALLELISM)
        val created = MutableStateFlow<List<String>>(emptyList())
        try {
            return coroutineScope {
                uris.map { uri ->
                    async {
                        val result = permits.withPermit {
                            try {
                                Result.success(store.import(uri).also { names -> created.update { it + names } })
                            } catch (e: ImageImportException) {
                                Result.failure(e)
                            }
                        }
                        _state.update { s -> s.copy(importing = s.importing?.let { it.copy(done = it.done + 1) }) }
                        result
                    }
                }.awaitAll()
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { store.delete(created.value) }
            throw e
        }
    }

    fun cancelImport() {
        importJob?.cancel()
    }

    // Le fichier retiré est laissé au ménage du démarrage: le supprimer ici pourrait doubler un envoi en cours.
    fun remove(name: String) = _state.update { it.copy(names = it.names - name) }

    fun clear() = _state.update { it.copy(names = emptyList()) }

    /** Après la mort du processus: reprend les images encore présentes. */
    fun restore(names: List<String>) {
        if (names.isEmpty() || _state.value.names.isNotEmpty()) return
        val present = names.filter { store.file(it) != null }.take(MAX_IMAGES_PER_MESSAGE)
        _state.update { it.copy(names = present) }
    }

    private companion object {
        const val PARALLELISM = 3
        const val UNREADABLE = "Image illisible."
        const val LIMIT_NOTICE = "$MAX_IMAGES_PER_MESSAGE images maximum par message : les suivantes n'ont pas été ajoutées."
    }
}

object ImageNotices {
    const val NO_VISION_DRAFT = "Ce modèle ne lit pas les images. Choisis-en un autre ou retire-les pour envoyer."
    const val NO_VISION_CHAT = "Ce modèle ne lit pas les images : celles de ce chat ne lui sont pas transmises."
    const val TOO_HEAVY = "Ces images sont trop lourdes pour un seul envoi. Retires-en quelques-unes."

    fun dropped(count: Int): String =
        "Conversation trop lourde : les $count plus anciennes images ne sont plus transmises à l'IA."

    /**
     * Avertissement si la requête dépasse probablement le contexte du modèle, sinon null. Simple indication: le coût
     * d'une image varie d'un modèle à l'autre. [context] 0 = inconnu.
     */
    fun context(images: Int, textChars: Int, context: Int): String? {
        if (images == 0 || context <= 0) return null
        val estimate = images.toLong() * TOKENS_PER_IMAGE + textChars / CHARS_PER_TOKEN
        if (estimate <= context) return null
        val rounded = ((estimate + 500) / 1000 * 1000).toInt()
        return "Environ ${formatInt(rounded)} tokens pour un contexte de ${formatInt(context)} : " +
            "le modèle risque de refuser. Envoie moins d'images à la fois."
    }

    private const val CHARS_PER_TOKEN = 4
}
