package app.fwchat.data.net

import androidx.test.core.app.ApplicationProvider
import app.fwchat.data.db.AppDatabase
import app.fwchat.data.db.inMemory
import app.fwchat.data.repo.ChatRepositoryImpl
import app.fwchat.domain.AsideAsk
import app.fwchat.domain.AsideUpdate
import app.fwchat.domain.CompactionKind
import app.fwchat.domain.GenParams
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.ReasoningEffort
import app.fwchat.domain.TextDiff
import app.fwchat.domain.placedOn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * `/btw` modifie une vraie base avec un vrai modele. Ignore sans NANOGPT_API_KEY. Facultatifs: LIVE_MODEL, LIVE_TOOLS=false
 * (protocole texte), LIVE_REPORT (fichier ou ecrire avant / apres, pour les lire).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LiveEditsTest {
    private val id = "nanogpt:" + (System.getenv("LIVE_MODEL") ?: "z-ai/glm-5.3-flash")
    private val withTools = System.getenv("LIVE_TOOLS") != "false"
    private fun report(text: String) { System.getenv("LIVE_REPORT")?.let { File(it).appendText(text + "\n") } }

    private val smoking = listOf(
        "On écrit un polar à Marseille. L’héroïne, c’est Mira Castel, inspectrice. Je joue Mira, tu fais le reste.",
        "La pluie s’est arrêtée vers six heures. Mira Castel sort du commissariat, remonte le col de son manteau et allume une cigarette. La première bouffée lui brûle la gorge. En face, le Bar des Colonnes lève son rideau de fer.\n\n« Déjà debout, inspectrice ? » lance Sauveur en essuyant son comptoir.",
        "Pas encore couchée, surtout. Je m’assois au comptoir et je pose mon paquet et mon briquet à côté de la tasse.",
        "Sauveur pousse vers elle le cendrier de verre sans qu’elle ait à demander. Il connaît ses habitudes. Il sert le café, serré, et se penche.\n\n« Le petit Valério, on l’a vu hier soir au Vieux-Port. Avec un type en imper beige. Ils se sont disputés, fort. »\n\nMira regarde la braise descendre vers ses doigts. Elle ne dit rien. Le silence, chez elle, est une façon d’interroger.",
        "« Quelle heure ? » je demande en recrachant la fumée.",
        "« Vingt-trois heures, peut-être un peu plus. J’avais déjà rentré les chaises. »\n\nIl agite la main devant son visage, l’air de rien. Il a arrêté il y a deux ans, et chaque matin elle le remet à l’épreuve.\n\nDehors, un camion de livraison klaxonne. Mira note l’heure dans son carnet, souligne deux fois.",
        "Je paie et je file au Vieux-Port. Je veux voir où ils se sont disputés.",
        "Le quai est encore luisant. Les pêcheurs déchargent des caisses de rougets, la glace fume dans l’air froid. Près de la troisième bitte d’amarrage, Mira s’accroupit : une tache brune, à demi lavée par la pluie, et un bouton de nacre.\n\nElle glisse le bouton dans un sachet. Quand elle se redresse, une quinte de toux la plie en deux. « Vous devriez lever le pied avec ces saletés », dit une voix derrière elle.",
        "Je me retourne. C’est qui ?",
        "Le docteur Hélène Aubanel, légiste, cheveux gris coupés court, thermos sous le bras.\n\n« Vos poumons, je finirai par les avoir sur ma table », ajoute-t-elle. Puis, plus bas : « On a repêché Valério à cinq heures. Pas noyé. Un coup à la tempe, avant l’eau. »\n\nMira écrase son mégot sous sa semelle. Le vent rabat ses cheveux, qui sentent le tabac froid.",
        "Je lui montre le bouton de nacre.",
        "Hélène le tient à la lumière. « Une chemise de prix. Pas celle de Valério, il portait un pull. » Elle rend le sachet.\n\nMira cherche machinalement dans sa poche, trouve le paquet vide, le froisse. Il va lui falloir passer au bureau de tabac avant midi, sinon elle sera infecte avec tout le monde.",
        "Je retourne au bureau et je fais analyser le bouton.",
        "Au labo, Karim travaille fenêtre ouverte malgré le froid : il sait qui va entrer. « Tu empestes », dit-il en souriant. Il pose le bouton sous la loupe binoculaire.\n\nUn feu de poubelle brûle au bout de la rue, une colonne de fumée noire monte derrière les toits. Karim ferme un œil. « Regarde. Des initiales gravées à l’envers. A. D. »\n\nMira a les doigts jaunis qui tremblent un peu sur le dossier. Trois heures sans rien, déjà.",
    )
    private val summary = "## Trame\nPolar à Marseille. Mira Castel, inspectrice et grosse fumeuse, apprend au Bar des Colonnes par Sauveur (ancien fumeur) que Valério s’est disputé vers 23 h au Vieux-Port avec un homme en imper beige.\n\n" +
        "## Personnages\n- Mira Castel : inspectrice, silencieuse, une cigarette toujours aux doigts, tousse beaucoup.\n- Sauveur : patron du bar.\n\n## Scène\nSur le quai, Mira a trouvé une tache brune et un bouton de nacre."

    private val chronology = listOf(
        "Raconte la journée où Lucie part de Lyon pour Brest.",
        "Lundi, à huit heures du matin, Lucie ferme la porte de son appartement de la Croix-Rousse. Elle a dit adieu à Paul la veille, dimanche soir, sur le quai de la Saône.\n\nLe train pour Paris part à neuf heures.",
        "Elle arrive à Paris, et ensuite ?",
        "Gare de Lyon, il est onze heures. Lucie traverse la ville en métro, sa valise contre les genoux, jusqu’à Montparnasse. Le train pour Brest part à midi.\n\nElle repense à Paul, à qui elle a dit adieu mardi soir, dans la cuisine, sans un mot de trop.",
        "Elle arrive à Brest le soir ?",
        "Il est seize heures quand le train entre en gare de Brest. La lumière du matin est rasante, et les mouettes crient déjà. Une femme l’attend au bout du quai : sa tante Annick, un parapluie rouge à la main.\n\n« Tu as fait bonne route ? » Lucie sourit. Elle a quitté Lyon trois jours plus tôt, et elle a l’impression d’être partie depuis un an.",
    )

    private suspend fun run(title: String, texts: List<String>, request: String, covered: Int?): Triple<List<Message>, List<Message>, AsideUpdate> {
        val key = System.getenv("NANOGPT_API_KEY")
        assumeTrue("NANOGPT_API_KEY absent", !key.isNullOrBlank())
        val db = AppDatabase.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val repo = ChatRepositoryImpl(db)
            val engine = ChatEngineImpl(
                repo,
                FakeModelRepository().apply { list.value = listOf(ModelInfo(id, id, 200_000, false, withTools, reasoningEfforts = listOf("low", "high", "max"))) },
                FakeSettings().apply { setApiKey(Provider.NANOGPT, key!!); setDefaultParams(GenParams(maxTokens = 12_000, reasoningEffort = ReasoningEffort.LOW)) },
                ProviderApis(
                    mapOf(
                        Provider.NANOGPT to NanoGptApiImpl(
                            OkHttpClient.Builder().readTimeout(180, TimeUnit.SECONDS).build(), System.getenv("NANOGPT_BASE_URL") ?: "https://nano-gpt.com/api",
                        ),
                    ),
                ),
                CoroutineScope(Dispatchers.Default),
            )
            val chat = repo.createChat(id, null, GenParams())
            repo.renameChat(chat, "t")
            var parent: String? = null
            texts.forEachIndexed { i, t ->
                parent = if (i % 2 == 0) repo.addUserMessage(chat, parent, t).id else repo.addAssistantPlaceholder(chat, parent!!, id).id.also {
                    repo.updateStreaming(it, t, null)
                    repo.finishMessage(it, MessageStatus.COMPLETE, "stop", null, null, null, null)
                }
            }
            val before = repo.getActivePath(chat)
            if (covered != null) repo.saveCompaction(before[covered - 1].id, CompactionKind.STORY, summary, id)
            val compactions = repo.getCompactions(chat)
            report("\n################ $title | $id | outils=$withTools\nDEMANDE : $request")
            val started = System.currentTimeMillis()
            var last: AsideUpdate? = null
            val steps = LinkedHashSet<String>()
            engine.aside(AsideAsk(chat, id, null, emptyList(), request)).collect { u -> last = u; u.text.status?.let { steps += it } }
            val result = last!!
            report("${(System.currentTimeMillis() - started) / 1000} s, étapes : $steps\nRÉPONSE : ${result.text.content}\nERREUR : ${result.error} ; ${result.edits}")
            val after = repo.getActivePath(chat)
            after.zip(before).forEachIndexed { i, (a, b) ->
                if (a.content == b.content) report("\n--- ${i + 1} inchangé") else {
                    report("\n--- ${i + 1} AVANT\n${b.content}\n--- ${i + 1} APRÈS\n${a.content}")
                    report("--- changements : " + TextDiff.diff(b.content, a.content).filter { it.kind != TextDiff.Kind.SAME }.joinToString(" | ") { (if (it.kind == TextDiff.Kind.ADDED) "+" else "-") + it.text })
                }
            }
            if (covered != null) {
                report("\n--- RÉSUMÉ APRÈS\n${repo.getCompactions(chat).single().summary}")
                assertFalse("resume corrige, donc a jour", repo.getCompactions(chat).placedOn(after).single().stale)
            }
            assertEquals(null, result.error)
            repo.undoEdits(repo.observeEditBatches(chat).first().single { it.id == result.edits!!.batchId }.edits.map { it.id })
            assertEquals("retour exact", before, repo.getActivePath(chat))
            assertEquals(compactions, repo.getCompactions(chat))
            report("\nAnnulation : textes d'origine rétablis à l'identique.")
            return Triple(before, after, result)
        } finally {
            db.close()
        }
    }

    @Test
    fun aSmokerNeverSmoked() = runBlocking {
        val (before, after, _) = run("TABAC", smoking, "Mira ne doit pas fumer. Enlève-le partout dans l'histoire.", covered = 8)
        val traces = Regex("cigar|tabac|m[ée]got|briquet|cendrier|bouff[ée]e|recrach|empest|jauni|\\bbraise|fumeu|poumons|ces saletés|fumée(?! noire)", RegexOption.IGNORE_CASE)
        val left = after.mapIndexedNotNull { i, m -> traces.find(m.content)?.let { "${i + 1}: ${it.value}" } }
        report("Traces restantes : $left")
        // Messages sans rapport: intacts, comme les phrases qui parlent d'une autre fumee.
        for (i in listOf(0, 6, 8, 10, 12)) assertEquals(before[i].content, after[i].content)
        assertTrue("la glace fume dans l’air froid" in after[7].content && "colonne de fumée noire" in after[13].content)
        assertTrue("$left", left.isEmpty())
    }

    @Test
    fun aConfusedChronologyIsRepaired() = runBlocking {
        val (before, after, _) = run("CHRONOLOGIE", chronology, "La chronologie n'est pas claire, corrige-la. Lucie est partie de Lyon lundi matin et arrive le jour même.", covered = null)
        assertFalse("mardi soir" in after[3].content)
        assertFalse("lumière du matin" in after[5].content || "trois jours plus tôt" in after[5].content)
        for (i in listOf(0, 2, 4)) assertEquals(before[i].content, after[i].content)
    }
}
