package app.fwchat.domain

/** Fournisseur d'inférence. Celui d'un chat se déduit de son modèle ([fromModelId]), sans migration. */
enum class Provider(val label: String) {
    FIREWORKS("Fireworks"),
    FEATHERLESS("Featherless"),
    NANOGPT("NanoGPT");

    companion object {
        /**
         * Les ids Fireworks commencent par « accounts/ », les ids NanoGPT par notre préfixe [NANOGPT_ID_PREFIX]; tout le
         * reste (ids HuggingFace « org/nom ») est Featherless.
         */
        fun fromModelId(id: String): Provider = when {
            id.startsWith("accounts/") -> FIREWORKS
            id.startsWith(NANOGPT_ID_PREFIX) -> NANOGPT
            else -> FEATHERLESS
        }
    }
}

/**
 * Préfixe INTERNE des ids NanoGPT: l'API utilise des ids « org/nom » indiscernables de ceux de Featherless. Un « : »
 * est impossible dans une organisation HuggingFace, donc aucun conflit. Jamais envoyé au serveur, jamais affiché.
 */
const val NANOGPT_ID_PREFIX = "nanogpt:"

/** Id tel que l'API du fournisseur l'attend (sans le préfixe interne NanoGPT). */
fun apiModelId(id: String): String = id.removePrefix(NANOGPT_ID_PREFIX)

/** Nom court affiché d'un modèle: « nanogpt:z-ai/glm-5.3:thinking » -> « glm-5.3:thinking ». */
fun shortModelName(id: String): String = apiModelId(id).substringAfterLast('/')

/** Plan Featherless (`GET /v1/plan`). */
data class PlanInfo(
    val name: String,
    /** Borne le contexte effectif de tous les modèles. */
    val maxContextLength: Int?,
    /** Unités de concurrence simultanées. */
    val concurrency: Int?,
    val credits: Double?,
)

private val KEY_PREFIXES = mapOf(
    "fw_" to Provider.FIREWORKS,
    "rc_" to Provider.FEATHERLESS,
    "sk-nano-" to Provider.NANOGPT,
)

/**
 * Service auquel appartient une clé API, d'après son préfixe. null = format inconnu (dont les anciennes clés NanoGPT,
 * de simples UUID): il faut alors le demander, jamais essayer la clé auprès de plusieurs services.
 */
fun detectProvider(key: String): Provider? {
    val k = key.trim()
    return KEY_PREFIXES.entries.firstOrNull { (prefix, _) -> k.startsWith(prefix) && k.length > prefix.length }?.value
}

/** Début de saisie d'un préfixe connu (« sk-na »): trop tôt pour dire que le service n'est pas reconnu. */
fun mayBecomeKnownKey(key: String): Boolean = key.trim().let { k -> KEY_PREFIXES.keys.any { it.startsWith(k) } }
