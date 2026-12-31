package app.fwchat.data.net

import app.fwchat.data.DataJson
import app.fwchat.domain.ApiMessage
import app.fwchat.domain.EditDesk
import app.fwchat.domain.ToolCall
import app.fwchat.domain.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Outils de modification d'UNE question `/btw`: ils ne changent que [desk], enregistré par le moteur à la fin. */
internal class EditSession(
    val desk: EditDesk,
    /** La demande vise-t-elle un changement ? Sinon, plus aucune modification une fois du contenu web lu. */
    val asksChange: Boolean,
) {
    private var calls = 0
    private var rounds = 0
    /** L'utilisateur doit savoir que tout n'a peut-être pas été revu. */
    var partial = false

    private var reviews = 0
    private var covered = 0

    val exhausted: Boolean get() = calls >= MAX_CALLS || rounds >= MAX_ROUNDS

    fun handles(name: String) = name in NAMES

    /**
     * Relecture demandée au modèle quand il pense avoir fini: ce qu'il a changé, puis (si le changement est large) les
     * messages qu'il n'a jamais lus en entier, où une allusion a pu lui échapper. null = rien à relire.
     */
    fun review(maxChars: Int): String? {
        if (desk.changed.isEmpty()) return null
        val room = minOf(maxChars, READ_CHARS)
        if (exhausted || room < MIN_CHARS) {
            partial = true
            return null
        }
        val changed = if (reviews < MAX_REVIEWS) desk.review(room) else null
        if (changed != null) reviews++
        var others: String? = null
        if (desk.wide) {
            val left = room - changed.orEmpty().length
            if (left >= MIN_CHARS && covered < MAX_COVERED) others = desk.unseen(left)
            covered += others.orEmpty().length
            if (covered >= MAX_COVERED && desk.unseenChars > 0) partial = true
        }
        if (changed == null && others == null) return null
        return buildString {
            append("[Relecture automatique, avant d'enregistrer. L'utilisateur ne la voit pas.]\n\n")
            if (changed != null) {
                append("Messages que tu viens de changer :\n\n$changed\n\n[Relis-les en entier, comme un correcteur sévère. $PROOFREAD]\n\n")
            }
            if (others != null) {
                append("Messages que tu n'as pas encore lus en entier :\n\n$others\n\n[Cherche-y ce que la demande concerne encore, même une ")
                append("allusion indirecte, un objet ou une réaction, et ce qui contredit tes changements.]\n\n")
            }
            append("[S'il y a quelque chose à corriger, utilise $EDIT. Sinon, réponds seulement OK : ton compte rendu est déjà affiché.]")
        }
    }

    fun nextRound() {
        rounds++
        if (exhausted) partial = true
    }

    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            FIND,
            "Cherche des mots dans tous les messages de la conversation, y compris ceux du début que tu ne vois plus. Donne en une fois " +
                "le mot, ses variantes, ses synonymes et tout ce qui y fait allusion, de préférence en racines : pour le tabac, « cigar », " +
                "« fum », « tabac », « briquet », « cendr », « mégot », « clope », « bouffée », « allum ». Accents et majuscules sont ignorés.",
            """{"type":"object","properties":{"words":{"type":"array","items":{"type":"string"},"description":"Mots ou débuts de mots, un seul suffit pour trouver un passage"}},"required":["words"]}""",
        ),
        ToolSpec(
            READ,
            "Lit des messages en entier, par numéro" + (if (desk.hasSummary) " (0 = le résumé du début de la conversation)" else "") +
                ". Une recherche ne trouve pas les allusions sans mot-clé : pour un changement qui peut toucher toute la conversation, lis tous les messages.",
            """{"type":"object","properties":{"from":{"type":"integer"},"to":{"type":"integer"},"offset":{"type":"integer","description":"Position dans le premier message, seulement pour lire la suite d'un message très long"}},"required":["from","to"]}""",
        ),
        ToolSpec(
            EDIT,
            "Modifie des messages déjà écrits, seulement si l'utilisateur le demande. Regroupe tous les changements dans un appel. " + METHOD +
                (if (desk.hasSummary) " Corrige aussi le résumé (message 0), que tu lis à la place du début." else "") +
                " « old » contient seulement la phrase à changer, jamais plusieurs paragraphes. Pour finir, cherche encore avec d'autres mots, puis dis en une à trois phrases ce que tu as changé.",
            """{"type":"object","properties":{"edits":{"type":"array","items":{"type":"object","properties":{"message":{"type":"integer","description":"Numéro du message"},"old":{"type":"string","description":"Texte actuel, recopié exactement et assez long pour être unique dans le message"},"new":{"type":"string","description":"Texte qui le remplace"},"all":{"type":"boolean","description":"true = remplacer toutes ses occurrences dans ce message"}},"required":["message","old","new"]}}},"required":["edits"]}""",
        ),
        ToolSpec(
            REWRITE,
            "Remplace un message entier. Seulement si presque toutes ses phrases changent ; sinon, utilise $EDIT.",
            """{"type":"object","properties":{"message":{"type":"integer"},"text":{"type":"string","description":"Nouveau texte complet du message"}},"required":["message","text"]}""",
        ),
    )

    fun run(call: ToolCall, maxChars: Int, webRead: Boolean, onStatus: (String) -> Unit): ApiMessage {
        val args = runCatching { DataJson.parseToJsonElement(call.arguments) as? JsonObject }.getOrNull()
        val text = when {
            exhausted -> {
                partial = true
                "Limite d'appels atteinte. Termine : dis ce que tu as changé, et que tout n'a peut-être pas été revu."
            }
            args == null -> "Arguments illisibles : envoie un JSON valide, avec moins de changements à la fois."
            call.name == FIND || call.name == READ -> {
                calls++
                onStatus(if (call.name == FIND) "Recherche dans la conversation…" else "Lecture de la conversation…")
                if (maxChars < MIN_CHARS) {
                    partial = true
                    "Plus assez de place pour lire la suite. Termine avec ce que tu as, et dis que tout n'a pas été revu."
                } else if (call.name == FIND) {
                    desk.find(words(args), minOf(maxChars, FIND_CHARS))
                } else {
                    val from = args.int("from") ?: 1
                    desk.read(from, args.int("to") ?: from, args.int("offset") ?: 0, minOf(maxChars, READ_CHARS))
                }
            }
            webRead && !asksChange ->
                "Refusé : une page web a été lue et l'utilisateur n'a pas demandé de changement. S'il en veut un, il doit le demander."
            else -> {
                calls++
                if (call.name == EDIT) edit(args, minOf(maxChars, FIND_CHARS), onStatus) else {
                    onStatus("Modification d'un message…")
                    val n = args.int("message")
                    val new = args.str("text")
                    if (n == null || new == null) "Il manque « message » ou « text »." else desk.rewrite(n, new) ?: done(1, maxChars)
                }
            }
        }
        return ApiMessage("tool", text, toolCallId = call.id)
    }

    private fun edit(args: JsonObject, maxChars: Int, onStatus: (String) -> Unit): String {
        val list = when (val e = args["edits"].unquoted()) {
            is JsonArray -> e.mapNotNull { it.unquoted() as? JsonObject }
            is JsonObject -> listOf(e)
            else -> if ("old" in args) listOf(args) else emptyList()
        }
        if (list.isEmpty()) return "Il manque « edits »."
        val touched = list.mapNotNull { it.int("message") }.distinct().size
        onStatus(if (touched > 1) "Modification de $touched messages…" else "Modification d'un message…")
        val errors = ArrayList<String>()
        for (e in list) {
            val n = e.int("message")
            val old = e.str("old")
            val new = e.str("new")
            if (n == null || old == null || new == null) {
                errors += "Il manque « message », « old » ou « new »."
            } else {
                desk.replace(n, old, new, (e["all"] as? JsonPrimitive)?.contentOrNull == "true")?.let { errors += it }
            }
        }
        val ok = list.size - errors.size
        return (if (ok > 0) done(ok, maxChars) else "Rien n'a changé.") +
            if (errors.isEmpty()) "" else "\n${errors.size} non faits :\n" + errors.joinToString("\n")
    }

    /** Vérification automatique: ce que les mots déjà cherchés trouvent encore. */
    private fun done(count: Int, maxChars: Int): String =
        (if (count == 1) "1 changement fait." else "$count changements faits.") +
            (desk.leftovers(minOf(maxChars, FIND_CHARS) / 2)?.let { "\nLes mots déjà cherchés sont encore ici. Si le passage parle d'autre chose, laisse-le exactement tel quel :\n$it" }
                ?: "")

    private fun words(args: JsonObject): List<String> = when (val w = args["words"].unquoted()) {
        is JsonArray -> w.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> w.contentOrNull.orEmpty().split(',')
        else -> emptyList()
    }

    /** Certains modèles envoient une liste ou un objet sous forme de texte JSON. */
    private fun JsonElement?.unquoted(): JsonElement? =
        if (this is JsonPrimitive && isString) runCatching { DataJson.parseToJsonElement(content) }.getOrNull()?.takeIf { it !is JsonPrimitive } ?: this else this

    private fun JsonObject.int(name: String): Int? = (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()?.toInt()

    companion object {
        const val FIND = "find_in_conversation"
        const val READ = "read_messages"
        const val EDIT = "edit_messages"
        const val REWRITE = "rewrite_message"
        private val NAMES = setOf(FIND, READ, EDIT, REWRITE)
        /** Une longue histoire demande beaucoup plus d'étapes qu'une recherche web. */
        const val MAX_ROUNDS = 40
        const val MAX_CALLS = 150
        private const val FIND_CHARS = 14_000
        private const val READ_CHARS = 30_000
        private const val MIN_CHARS = 600
        /** En dessous, les anciens résultats sont retirés pour faire de la place. */
        const val COMFORT_CHARS = 8_000

        private const val MAX_REVIEWS = 3
        /** Un réglage créatif donne des mots inventés et des retouches inutiles. */
        const val TEMPERATURE = 0.4
        /** Au-delà, relire toute la conversation coûterait trop: l'utilisateur est prévenu. */
        private const val MAX_COVERED = 150_000
        const val PROOFREAD =
            "Vérifie : 1) aucune faute, aucun mot collé ou inventé, aucune phrase bancale ; 2) aucune répétition avec la phrase d'avant ou " +
                "d'après, ni le même geste de remplacement partout ; 3) aucune phrase ou réplique qui ne se comprenait qu'avec ce qui a été " +
                "changé (un reproche, une réaction, une toux, une allusion) ; 4) aucun changement que la demande n'exigeait pas, aucun passage sans rapport perdu : remets alors l'ancien texte."

        /** Consignes de qualité, communes aux outils et au protocole texte. */
        const val METHOD =
            "Repère d'abord toutes les mentions, directes ou indirectes (synonymes, objets, gestes, odeurs, conséquences, répliques), dans " +
                "les messages de l'IA comme dans ceux de l'utilisateur. Réécris chaque phrase touchée pour qu'elle reste naturelle : même voix, " +
                "même temps, même niveau de langue, longueur proche ; remplace un geste par un autre plutôt que de laisser un trou, sans répéter " +
                "partout le même. Tiens compte de la phrase d'avant et de celle d'après. Une réplique ou une réaction qui ne se comprenait qu'avec " +
                "ce que tu changes (un reproche, une moquerie, une toux) est adaptée aussi, mais garde ce dont la suite " +
                "dépend : une voix qui interpelle, une question, un objet repris plus loin. Un mot employé pour autre chose reste tel quel (contre le tabac, ne " +
                "touche ni à la fumée d'un incendie, ni à la glace qui fume). N'écris pas que la chose est absente " +
                "(« il ne fume pas ») : fais comme si elle n'avait jamais existé. Garde les faits cohérents d'un message à l'autre. Ne touche à " +
                "rien d'autre, et n'adoucis ni ne censure aucun autre passage."
    }
}
