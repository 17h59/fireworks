package app.fwchat.domain

/**
 * Copie de travail des messages d'un fil, numérotés de 1 à N; 0 = le résumé du début (compactage). Les changements restent
 * ici jusqu'à [plan]: rien n'est écrit tant que la demande n'est pas menée à bien.
 */
class EditDesk(path: List<Message>, summary: Compaction? = null) {
    private class Item(val id: String, val label: String, val original: String, var text: String = original)

    private val items = LinkedHashMap<Int, Item>().apply {
        if (summary != null) put(SUMMARY, Item(summary.id, "Résumé du début", summary.summary))
        path.forEachIndexed { i, m ->
            put(i + 1, Item(m.id, "Message ${i + 1} (${if (m.role == Role.USER) "utilisateur" else "IA"})", m.content))
        }
    }
    /** Messages dont la forte réduction a déjà été signalée. */
    private val warned = HashSet<Int>()
    private val reminded = HashSet<String>()
    private val warnedCuts = HashSet<String>()
    private val searched = LinkedHashSet<String>()
    /** Messages changés que le modèle n'a pas encore relus. */
    private val unread = java.util.TreeSet<Int>()
    /** Messages lus en entier. */
    private val seen = HashSet<Int>()

    val size: Int = path.size
    val hasSummary: Boolean get() = SUMMARY in items
    val numbers: List<Int> get() = items.keys.toList()
    /** Le changement concerne-t-il plus qu'un message précis ? */
    val wide: Boolean get() = searched.isNotEmpty() || changed.size > 1

    /** Messages encore jamais lus en entier, autant que [maxChars] le permet; ils comptent ensuite comme lus. */
    fun unseen(maxChars: Int): String? {
        val out = StringBuilder()
        for ((n, item) in items) {
            if (n in seen || n in unread || item.text.isBlank()) continue
            val block = "=== ${item.label} ===\n${item.text}\n\n"
            if (out.isNotEmpty() && out.length + block.length > maxChars) break
            if (block.length > maxChars) continue
            out.append(block)
            seen += n
        }
        return out.toString().trimEnd().ifEmpty { null }
    }

    /** Caractères jamais lus en entier. */
    val unseenChars: Int get() = items.filterKeys { it !in seen }.values.sumOf { it.text.length }

    val changed: List<Int> get() = items.filterValues { it.text != it.original }.keys.toList()

    fun text(n: Int): String? = items[n]?.text
    fun label(n: Int): String = items[n]?.label ?: "Message $n"

    fun plan(): List<PlannedEdit> = changed.map { n -> items.getValue(n).let { PlannedEdit(it.id, n == SUMMARY, it.original, it.text) } }

    // ---------------------------------------------------------------- lecture

    /** Passages contenant un des [terms], sans tenir compte des accents ni de la casse. */
    fun find(terms: List<String>, maxChars: Int): String {
        val wanted = terms.map { it.trim() }.filter { it.length >= 2 }.distinct()
        if (wanted.isEmpty()) return "Donne au moins un mot de deux lettres."
        searched += wanted
        return matches(wanted, maxChars) ?: "Aucun passage ne contient : ${wanted.joinToString(", ")}."
    }

    /** Ce que les recherches déjà faites trouvent encore, sans redire ce qui a déjà été signalé: insister ferait modifier des passages sans rapport. */
    fun leftovers(maxChars: Int): String? = if (searched.isEmpty()) null else matches(searched.toList(), maxChars, reminded)

    private fun matches(terms: List<String>, maxChars: Int, known: MutableSet<String>? = null): String? {
        val out = StringBuilder()
        val more = ArrayList<Int>()
        var found = 0
        for ((n, item) in items) {
            val folded = LooseText.fold(item.text, fuzzy = true)
            val hits = terms.flatMap { LooseText.search(folded, it) }.distinct().sorted()
            val excerpts = excerpts(item.text, hits).filter { known?.add(it) != false }
            if (excerpts.isEmpty()) continue
            found++
            val shown = excerpts.take(MAX_EXCERPTS)
            val block = "${item.label} :\n" + shown.joinToString("\n") { "- $it" } +
                (if (excerpts.size > shown.size) "\n- et ${excerpts.size - shown.size} autres passages : lis ce message" else "") + "\n"
            if (out.length + block.length > maxChars) more += n else out.append(block)
        }
        if (found == 0) return null
        if (more.isNotEmpty()) out.append("Passages aussi dans : ${more.joinToString(", ")}. Lis ces messages.\n")
        return out.toString().trimEnd()
    }

    private fun excerpts(text: String, hits: List<Int>): List<String> {
        val ranges = ArrayList<IntRange>()
        for (h in hits) {
            var a = maxOf(0, h - AROUND)
            var b = minOf(text.length, h + AROUND)
            while (a > 0 && !text[a - 1].isWhitespace()) a--
            while (b < text.length && !text[b].isWhitespace()) b++
            val last = ranges.lastOrNull()
            if (last != null && a <= last.last) ranges[ranges.lastIndex] = last.first..maxOf(last.last, b - 1) else ranges += a until b
        }
        return ranges.map { r -> (if (r.first > 0) "[…] " else "") + text.substring(r).trim() + (if (r.last < text.length - 1) " […]" else "") }
    }

    /** Messages [from] à [to] en entier, autant que [maxChars] le permet; dit comment lire la suite. */
    fun read(from: Int, to: Int, offset: Int, maxChars: Int): String {
        val wanted = items.keys.filter { it in minOf(from, to)..maxOf(from, to) }
        if (wanted.isEmpty()) return "Aucun message à ces numéros : ils vont de 1 à $size" + (if (hasSummary) ", 0 pour le résumé." else ".")
        val out = StringBuilder()
        for ((i, n) in wanted.withIndex()) {
            val item = items.getValue(n)
            val start = if (i == 0) offset.coerceIn(0, item.text.length) else 0
            val left = maxChars - out.length - item.label.length - 60
            val body = item.text.substring(start)
            when {
                body.length <= left -> {
                    out.append("=== ${item.label} ===\n").append(body).append("\n\n")
                    seen += n
                }
                // Un message trop long pour un seul résultat est lu en plusieurs fois.
                i == 0 -> {
                    val end = start + body.take(maxOf(left, 200)).let { cut -> cut.lastIndexOf('\n').takeIf { it > cut.length / 2 } ?: cut.length }
                    return "=== ${item.label}, caractères $start à $end sur ${item.text.length} ===\n${item.text.substring(start, end)}\n\n" +
                        "[Suite : from=$n, to=${wanted.last()}, offset=$end]"
                }
                else -> return out.append("[Suite : from=$n, to=${wanted.last()}]").toString()
            }
        }
        return out.toString().trimEnd()
    }

    // ---------------------------------------------------------------- changements

    /** Remplace [old] par [new]. Retourne null si c'est fait, sinon ce que le modèle doit corriger. */
    fun replace(n: Int, old: String, new: String, all: Boolean): String? {
        val item = items[n] ?: return unknown(n)
        if (old.isBlank()) return "Message $n : le texte à remplacer est vide."
        val places = LooseText.find(item.text, old)
        if (places.isEmpty()) {
            val elsewhere = items.keys.filter { it != n && LooseText.find(items.getValue(it).text, old).isNotEmpty() }
            if (elsewhere.isNotEmpty()) return "Message $n : ce texte n'y est pas, il est dans : ${elsewhere.joinToString(", ")}."
            if (new.isNotBlank() && LooseText.find(item.text, new).isNotEmpty()) return "Message $n : ce changement est déjà fait."
            val near = LooseText.nearest(item.text, old)
            return "Message $n : texte introuvable, recopie-le exactement." + (near?.let { " Passage le plus proche : $it" } ?: " Relis ce message.")
        }
        if (places.size > 1 && !all) {
            return "Message $n : ce texte y est ${places.size} fois. Recopie une phrase plus longue, ou mets all=true pour toutes :\n" +
                excerpts(item.text, places.map { it.first }).take(3).joinToString("\n") { "- $it" }
        }
        // Un long passage remplacé par quelques mots emporte souvent des phrases sans rapport.
        if (old.length > LONG_CUT && new.length < old.length * 0.6 && warnedCuts.add("$n:$old")) {
            return "Message $n : tu supprimes ${old.length - new.length} caractères d'un coup. Change seulement les phrases concernées, une par une, " +
                "et garde tout le reste. Si tout ce passage doit vraiment disparaître, renvoie le même changement."
        }
        var text = item.text
        for (p in places.reversed()) text = LooseText.replace(text, p, new)
        return store(n, item, text)
    }

    fun rewrite(n: Int, new: String): String? {
        val item = items[n] ?: return unknown(n)
        val text = LooseText.harmonize(item.text, new.trim())
        if (text.length < item.text.length * 0.6 && warned.add(n)) {
            return "Message $n : ton texte est bien plus court que l'original (${text.length} caractères au lieu de ${item.text.length}). " +
                "Écris le message entier, sans résumer. Si l'utilisateur a demandé de raccourcir, renvoie le même appel."
        }
        return store(n, item, text)
    }

    private fun store(n: Int, item: Item, text: String): String? {
        if (text.isBlank() && item.text.isNotBlank()) return "Message $n : il deviendrait vide. Garde ou écris au moins une phrase."
        item.text = text
        unread += n
        return null
    }

    /** Un changement par ligne, avec les mots qui l'entourent. */
    private fun changes(item: Item): String {
        val parts = TextDiff.diff(item.original, item.text)
        val out = ArrayList<String>()
        var i = 0
        while (i < parts.size) {
            if (parts[i].kind == TextDiff.Kind.SAME) { i++; continue }
            val lead = parts.getOrNull(i - 1)?.text.orEmpty().takeLast(40)
            val before = StringBuilder()
            val after = StringBuilder()
            // Des changements séparés par quelques mots se lisent mieux ensemble.
            while (i < parts.size && (parts[i].kind != TextDiff.Kind.SAME || (parts[i].text.length < 25 && i < parts.lastIndex))) {
                if (parts[i].kind != TextDiff.Kind.ADDED) before.append(parts[i].text)
                if (parts[i].kind != TextDiff.Kind.REMOVED) after.append(parts[i].text)
                i++
            }
            val tail = parts.getOrNull(i)?.text.orEmpty().take(25)
            out += "- « $lead$before$tail » => « $lead$after$tail »".replace('\n', ' ')
        }
        return out.joinToString("\n")
    }

    /**
     * Messages changés depuis la dernière relecture: texte actuel en entier, et liste des changements. null = rien
     * de nouveau à relire.
     */
    fun review(maxChars: Int): String? {
        val out = StringBuilder()
        val iterator = unread.iterator()
        while (iterator.hasNext()) {
            val n = iterator.next()
            val item = items.getValue(n)
            if (item.text != item.original) {
                val block = "=== ${item.label}, texte actuel ===\n${item.text}\n--- changements (avant => après) ---\n${changes(item)}\n\n"
                if (out.isNotEmpty() && out.length + block.length > maxChars) break
                out.append(if (block.length > maxChars) block.take(maxChars) + "\n[coupé]\n\n" else block)
            }
            seen += n
            iterator.remove()
        }
        return out.toString().trimEnd().ifEmpty { null }
    }

    private fun unknown(n: Int) = if (n == SUMMARY) "Il n'y a pas de résumé dans cette conversation." else "Le message $n n'existe pas : ils vont de 1 à $size."

    companion object {
        const val SUMMARY = 0
        private const val LONG_CUT = 220
        private const val AROUND = 110
        private const val MAX_EXCERPTS = 6
    }
}
