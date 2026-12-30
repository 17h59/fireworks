package app.fwchat.domain

import kotlinx.serialization.Serializable
import java.net.URI

/** Outil proposé au modèle. [parameters] = schéma JSON des arguments. */
data class ToolSpec(val name: String, val description: String, val parameters: String)

/** Appel d'outil demandé par le modèle. [arguments] = JSON brut, pas forcément valide. */
data class ToolCall(val id: String, val name: String, val arguments: String)

@Serializable
data class WebSource(val title: String, val url: String)

/** Ce qu'une réponse a cherché sur le web, gardé avec elle (les textes trouvés ne le sont pas). */
@Serializable
data class WebTrace(val searches: List<String> = emptyList(), val sources: List<WebSource> = emptyList())

data class WebResult(val source: WebSource, val text: String)

/** Accès au web par un service externe: il ne reçoit que la requête ou l'adresse, jamais la conversation. */
interface WebTools {
    suspend fun search(query: String): List<WebResult>
    /** Texte de la page, au plus [maxChars] caractères environ. */
    suspend fun read(url: String, maxChars: Int): String
}

/** [message] est lisible par l'utilisateur et par le modèle. */
class WebException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Adresses que le modèle a le droit d'ouvrir: celles des résultats de recherche ou écrites par l'utilisateur. Une page
 * piégée ne peut donc pas lui faire envoyer des données dans une adresse fabriquée.
 */
class UrlGate(known: Collection<String> = emptyList()) {
    private val allowed = known.mapNotNullTo(HashSet(), ::normalize)

    fun allow(url: String) { normalize(url)?.let { allowed += it } }
    fun allows(url: String): Boolean = normalize(url)?.let { it in allowed } == true

    companion object {
        private val IN_TEXT = Regex("https?://[^\\s<>\"'`]+", RegexOption.IGNORE_CASE)

        /** Adresses écrites dans un texte, sans la ponctuation qui les suit. */
        fun urlsIn(text: String): List<String> = IN_TEXT.findAll(text).map { m ->
            var u = m.value.trimEnd('.', ',', ';', ':', '!', '?', '»', '*', '_', ']', '}')
            while (u.endsWith(')') && u.count { it == '(' } < u.count { it == ')' }) u = u.dropLast(1)
            u
        }.toList()

        /** Forme comparable d'une adresse publique http(s), null si elle est refusée (locale, IP, identifiants, malformée). */
        fun normalize(url: String): String? {
            val uri = try {
                URI(url.trim().replace(" ", "%20").replace("|", "%7C"))
            } catch (e: Exception) {
                return null
            }
            if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
            val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
            if (uri.rawUserInfo != null || !isPublic(host)) return null
            val port = uri.port.takeIf { it > 0 && it != 80 && it != 443 }?.let { ":$it" }.orEmpty()
            val path = uri.rawPath.orEmpty().trimEnd('/')
            // http et https de la même page sont équivalents: seul le service externe s'y connecte.
            return host + port + path + uri.rawQuery?.let { "?$it" }.orEmpty()
        }

        private fun isPublic(host: String): Boolean =
            '.' in host && ':' !in host && !host.all { it.isDigit() || it == '.' } &&
                !Regex("^0x|\\.0x").containsMatchIn(host) &&
                listOf(".local", ".localhost", ".internal", ".lan", ".home", ".intranet", ".arpa", ".corp").none { host.endsWith(it) }
    }
}

/** Nom de site lisible: « lemonde.fr ». */
fun siteName(url: String): String = try {
    URI(url).host?.removePrefix("www.")
} catch (e: Exception) {
    null
} ?: url.take(40)
