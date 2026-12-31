package app.fwchat.data.net

import app.fwchat.domain.ApiMessage
import app.fwchat.domain.ChatRequest
import app.fwchat.domain.CompactionException
import app.fwchat.domain.CompactionText
import app.fwchat.domain.EditDesk
import app.fwchat.domain.FireworksException
import app.fwchat.domain.GenParams
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.StreamEvent
import kotlinx.coroutines.flow.Flow

/**
 * Modifications avec un modèle sans outils: il relit la conversation par morceaux et répond par des blocs AVANT / APRÈS.
 * Ne change que [EditDesk]. Une réponse illisible est une [CompactionException]: l'appelant n'applique alors rien.
 */
internal class TextEditor(
    private val modelId: String,
    private val info: ModelInfo?,
    private val systemPrompt: String?,
    context: Int,
    private val charsPerToken: Double,
    private val call: suspend (ChatRequest) -> Flow<StreamEvent>,
) {
    private var limit = if (context > 0) context else 32_768
    /** Des changements demandés n'ont pas pu être faits. */
    var partial = false
        private set

    /** @return ce qui a été changé, en une ou plusieurs phrases du modèle. */
    suspend fun edit(desk: EditDesk, request: String, onStatus: (String) -> Unit): String {
        val reports = ArrayList<String>()
        pass(desk, request, false, reports, onStatus)
        // Relecture: les fautes, les allusions oubliées, et la cohérence d'un morceau à l'autre.
        if (desk.changed.isNotEmpty()) pass(desk, request, true, reports, onStatus)
        return reports.distinct().joinToString("\n\n")
    }

    private suspend fun pass(desk: EditDesk, request: String, check: Boolean, reports: MutableList<String>, onStatus: (String) -> Unit) {
        val done = ArrayList<String>()
        var at = 0
        val numbers = desk.numbers
        var offset = 0
        while (at < numbers.size) {
            val output = minOf(MAX_OUTPUT, limit / 3)
            val room = ((limit - output - 1500) * 0.85 * charsPerToken).toInt() - request.length - done.sumOf { it.length } - context().length
            if (room < 1500) throw CompactionException("Le contexte de ce modèle est trop petit pour modifier la conversation.")
            // La sortie recopie les passages changés: un morceau reste donc plus petit que ce qu'elle peut contenir.
            val size = minOf(room, (output * charsPerToken * 1.5).toInt())
            val chunk = StringBuilder()
            var next = at
            var nextOffset = offset
            while (next < numbers.size) {
                val text = desk.text(numbers[next]).orEmpty()
                val rest = text.substring(nextOffset.coerceAtMost(text.length))
                if (chunk.length + rest.length > size) {
                    if (chunk.isEmpty()) {
                        val cut = rest.take(size).let { c -> c.lastIndexOf('\n').takeIf { it > size / 2 } ?: c.length }
                        chunk.append(block(desk, numbers[next], rest.take(cut)))
                        nextOffset += cut
                    }
                    break
                }
                chunk.append(block(desk, numbers[next], rest))
                next++
                nextOffset = 0
            }
            val progress = if (at == 0 && next >= numbers.size) "" else " (${at + 1}/${numbers.size})"
            onStatus((if (check) "Vérification…" else "Relecture de la conversation…") + progress)
            val before = desk.changed.size
            try {
                step(desk, prompt(request, chunk.toString(), done, check), output, done, reports)
            } catch (e: FireworksException.ContextLengthExceeded) {
                if (limit < 4000) throw e
                limit /= 2
                continue
            }
            val changed = desk.changed.size
            if (changed > before) onStatus("Modification de $changed message${if (changed > 1) "s" else ""}…")
            at = next
            offset = nextOffset
        }
    }

    private suspend fun step(desk: EditDesk, prompt: String, output: Int, done: MutableList<String>, reports: MutableList<String>) {
        val messages = arrayListOf(ApiMessage("user", prompt))
        repeat(2) { attempt ->
            val answer = ask(messages, output)
            val parsed = EditProtocol.parse(answer)
                ?: if (attempt == 0) {
                    messages += ApiMessage("assistant", answer.ifBlank { "…" })
                    messages += ApiMessage("user", "Je ne peux pas lire cette réponse. Réponds uniquement avec des blocs, ou avec RIEN.\n\n$FORMAT")
                    return@repeat
                } else {
                    throw CompactionException("Le modèle n'a pas répondu dans la forme attendue : rien n'a été modifié. Réessaie ou choisis un autre modèle.")
                }
            val errors = ArrayList<String>()
            for (b in parsed.blocks) {
                val error = desk.replace(b.message, b.old, b.new, all = false)
                if (error == null) done += "Message ${b.message} : « ${b.old.short()} » → « ${b.new.short()} »" else if ("déjà fait" !in error) errors += error
            }
            while (done.sumOf { it.length } > MAX_DONE) done.removeAt(0)
            if (parsed.report.isNotBlank() && parsed.blocks.isNotEmpty()) reports += parsed.report
            if (errors.isEmpty()) return
            if (attempt == 1) { partial = true; return }
            messages += ApiMessage("assistant", answer)
            messages += ApiMessage("user", "Les autres blocs sont appliqués, mais pas ceux-ci :\n${errors.joinToString("\n")}\n\nRenvoie seulement ces blocs, corrigés.")
        }
    }

    private suspend fun ask(messages: List<ApiMessage>, output: Int): String {
        var effort = true
        while (true) {
            val text = StringBuilder()
            var finish: String? = null
            try {
                call(auxiliaryRequest(modelId, info, messages, GenParams(temperature = 0.4, maxTokens = output), lowEffort = effort)).collect {
                    if (it is StreamEvent.ContentDelta) text.append(it.text)
                    if (it is StreamEvent.Finish) finish = it.reason
                }
            } catch (e: FireworksException.Http) {
                if (e.code !in setOf(400, 422) || !effort) throw e
                effort = false
                continue
            }
            if (finish == "length") partial = true
            return text.toString().replace(CompactionText.THINK, "").trim()
        }
    }

    private fun String.short() = replace('\n', ' ').let { if (it.length > 160) it.take(160) + "…" else it }

    private fun block(desk: EditDesk, n: Int, text: String) = "=== ${desk.label(n)}, numéro $n ===\n$text\n\n"

    private fun context(): String = systemPrompt?.takeIf { it.isNotBlank() }
        ?.let { "Consignes de départ de cette conversation, pour information :\n<consignes>\n${it.take((limit / 6 * charsPerToken).toInt())}\n</consignes>\n\n" }.orEmpty()

    private fun prompt(request: String, chunk: String, done: List<String>, check: Boolean): String = buildString {
        append("Tu corriges des messages déjà écrits d'une conversation. N'y réponds pas et ne la continue pas.\n\n")
        append(context())
        append("Demande de l'utilisateur :\n<demande>\n$request\n</demande>\n\n")
        append(EditSession.METHOD).append("\n\n")
        if (done.isNotEmpty()) append("Changements déjà faits, à garder cohérents :\n${done.joinToString("\n") { "- $it" }}\n\n")
        append("Messages à relire :\n<messages>\n${chunk.trimEnd()}\n</messages>\n\n")
        if (check) append("Une première correction a déjà été faite. Relis le résultat comme un correcteur sévère. ${EditSession.PROOFREAD} Change seulement ce qui ne va pas, ou a été oublié ; sinon, écris RIEN.\n\n")
        append(FORMAT)
        append("\n\nRappel de la demande : ").append(request.take(1500))
    }

    private companion object {
        const val MAX_OUTPUT = 16_000
        const val MAX_DONE = 6_000
        const val FORMAT =
            "Réponds uniquement avec un bloc par passage à changer, dans cette forme exacte :\n\n" +
                "MESSAGE 3\n<<<<<<< AVANT\nphrase actuelle, recopiée exactement\n=======\nphrase corrigée\n>>>>>>> APRES\n\n" +
                "AVANT doit être recopié mot pour mot et n'apparaître qu'une fois dans le message : prends la phrase entière. Après le dernier " +
                "bloc, écris une ligne « BILAN : » suivie d'une phrase qui dit ce que tu as changé. S'il n'y a rien à changer, écris seulement RIEN."
    }
}

/** Réponse d'un modèle sans outils. */
internal object EditProtocol {
    class Block(val message: Int, val old: String, val new: String)
    class Answer(val blocks: List<Block>, val report: String)

    private val HEADER = Regex("(?:message|num[eé]ro)[^0-9\\n]{0,12}(\\d+)", RegexOption.IGNORE_CASE)
    private val OPEN = Regex("^[\\s>*`]*<{3,}.*$")
    private val MIDDLE = Regex("^\\s*={3,}\\s*$")
    private val CLOSE = Regex("^\\s*>{3,}.*$")
    private val REPORT = Regex("^[\\s*#]*BILAN[\\s*]*:[\\s*]*", RegexOption.IGNORE_CASE)
    private val NOTHING = Regex("^[\\s*#`\"«]*RIEN\\b[^\\n]{0,40}$", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    /** null = illisible. Un dernier bloc coupé est ignoré. */
    fun parse(answer: String): Answer? {
        val blocks = ArrayList<Block>()
        val report = StringBuilder()
        var message: Int? = null
        var old: StringBuilder? = null
        var new: StringBuilder? = null
        var inReport = false
        for (line in answer.lines()) {
            val o = old
            val n = new
            when {
                o == null && OPEN.matches(line) -> {
                    inReport = false
                    HEADER.find(line)?.let { message = it.groupValues[1].toInt() }
                    old = StringBuilder()
                }
                o != null && n == null -> if (MIDDLE.matches(line)) new = StringBuilder() else o.append(line).append('\n')
                o != null && n != null -> if (CLOSE.matches(line)) {
                    message?.let { blocks += Block(it, o.toString().trim('\n'), n.toString().trim('\n')) }
                    old = null
                    new = null
                } else n.append(line).append('\n')
                REPORT.containsMatchIn(line) -> {
                    inReport = true
                    report.append(line.replace(REPORT, "").trim())
                }
                inReport -> report.append('\n').append(line)
                else -> HEADER.find(line)?.let { message = it.groupValues[1].toIntOrNull() ?: message }
            }
        }
        if (blocks.isEmpty() && !NOTHING.containsMatchIn(answer)) return null
        return Answer(blocks, report.toString().trim().trim('`').trim())
    }
}
