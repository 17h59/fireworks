package app.fwchat.data.net

import app.fwchat.domain.CompactionKind
import app.fwchat.domain.EngineEvent
import app.fwchat.domain.GenParams
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.ProviderApis
import app.fwchat.domain.ReasoningEffort
import app.fwchat.domain.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Compactage reel d'une histoire inventee de douze tours. Ignore sans NANOGPT_API_KEY. LIVE_MODEL et LIVE_REPORT
 * (fichier ou ecrire le resume et la suite, pour les lire) sont facultatifs.
 */
class LiveCompactionTest {
    private val turns = listOf(
        "On écrit une histoire ensemble. Moi je joue Mira, toi le narrateur et les autres. Jamais de scène dans les rêves, ça m'agace." to
            "Je pousse la porte du phare de Kerval. Elle grince, comme toujours. L'air sent le sel et le pétrole froid. Trois ans que je n'ai pas mis les pieds ici, et la première chose que je vois, c'est la montre de Tobias posée sur la table. Elle marche encore.\n\nJe ne la touche pas tout de suite. J'écoute. Le phare a une respiration à lui, un souffle long qui monte par l'escalier et redescend par la cheminée. Petite, je croyais que c'était la mer. Tobias disait que non. Tobias disait que la mer, elle, s'arrêtait parfois pour reprendre haleine.\n\nSur le mur, les cirés pendent encore. Deux jaunes, un noir. Le noir était le sien. Il goutte.",
        "Je la prends et je la cache dans ma botte gauche." to
            "Le métal est tiède. Ça, je ne me l'explique pas. Je glisse la montre dans ma botte gauche, contre la cheville, et je me redresse juste à temps. Des pas dans l'escalier. Lourds, réguliers. Un homme qui n'a pas peur du bruit qu'il fait.\n\nJ'essuie mes mains sur mon pantalon. Ridicule. On ne devient pas voleuse en reprenant ce qui appartient à son frère. C'est ce que je me répète pendant que l'ombre grandit sur le mur, d'abord une épaule, puis une lampe, puis un visage que je ne connais pas.\n\nIl s'arrête sur la dernière marche. Il ne me demande pas qui je suis. C'est pire.",
        "C'est qui ?" to
            "— Élias Corvan, dit-il avant que je demande. Gardien. Enfin, ce qu'il en reste.\n\nIl lui manque deux doigts à la main droite. Il tient sa lampe avec les trois autres, et sa voix racle comme une barque sur les galets. Il regarde la table. La poussière dessine encore un rond vide.\n\n— Vous avez ses yeux, il ajoute. Ceux du petit qui montait.\n\nIl passe devant moi sans se presser et remet une bûche dans le poêle. Ses gestes sont précis, économes. Un homme qui vit seul depuis longtemps et qui a rangé chaque chose à la place où sa main la trouvera dans le noir.",
        "Je mens. Je dis que je suis venue pour vendre le phare." to
            "— Je viens vendre, je dis.\n\nLe mensonge sort tout seul. Élias hoche la tête, lentement, à sa manière à lui, comme s'il comptait les vagues.\n\n— Pardi. On vend tout, de nos jours.\n\nIl ne me croit pas. Il n'a pas parlé de la montre non plus.\n\n— Et vous en demandez combien ?\n\nJe n'ai pas de chiffre. Je n'y avais même pas pensé. Je dis quarante mille, au hasard, et je vois passer sur sa bouche quelque chose qui pourrait être un sourire si on était gentil. Je ne suis pas gentille. Il pousse un tabouret vers moi du bout du pied.",
        "Je lui demande ce qu'il sait de Tobias." to
            "— Votre frère ? Il est monté un soir, le 14 novembre. Il n'est pas redescendu. Pardi, j'ai compté les marches après lui. Cent douze. Il en manquait une.\n\nJe ris. Lui non.\n\n— C'était quoi, comme soir ? je demande.\n\n— Un soir sans vent. Ça n'arrive jamais, ici. Même les mouettes se taisaient. Il avait un carnet sous le bras et l'air pressé de ceux qui ont trouvé quelque chose. Je lui ai dit de manger d'abord. Il a ri. Il riait comme vous, un peu trop haut.",
        "Je monte compter les marches moi-même." to
            "Cent neuf. Cent dix. Cent onze. Ma main cherche la suivante et trouve la trappe. Il manque bien une marche. Entre la cent onzième et le palier, la pierre est lisse, neuve, d'un gris qui n'a rien à faire ici.\n\nJe recompte en descendant. Je recompte en remontant. La spirale me tourne dans le ventre et la rampe est glacée, poisseuse de sel. Par la meurtrière, la mer est noire et plate comme une plaque de tôle.\n\nÀ genoux, je passe les doigts sur le joint. Du mortier frais. Enfin, frais : trois ans, peut-être. Quelqu'un a pris son temps. Quelqu'un a lissé ça au pouce.",
        "Je gratte la pierre avec mon couteau." to
            "La lame dérape. Dessous, du bois, puis du creux. Je creuse encore. Une clé de laiton tombe dans ma paume, le chiffre 7 gravé sur l'anneau. En bas, Élias a cessé de marcher. Il écoute.\n\nJe referme la main dessus, si fort que l'anneau me mord la peau. Le carnet, lui, n'est pas là. J'enfonce le bras jusqu'au coude, je ne ramène que de la sciure et une plume grise.\n\nLe silence dure. Puis une marche craque, tout en bas, et une autre. Il ne monte pas. Il recule.",
        "Je redescends en cachant la clé, et je lui propose un marché : il m'aide, je ne vends pas." to
            "— Un marché, il répète.\n\nIl pose la lampe. Dans la lumière, je vois la cicatrice qui lui barre la gorge.\n\n— Alors promettez-moi une chose. N'allumez jamais la grande lampe. Jamais. Même si elle vous le demande.\n\n« Elle » ?\n\nJe promets. Je promets toujours trop vite.\n\nIl me tend la main gauche, la bonne. Je la serre. Elle est sèche, brûlante. On reste comme ça une seconde de trop, et je vois qu'il a peur. Pas de moi. Il jette un coup d'œil au plafond, là où l'escalier s'enfonce dans l'ombre, et il baisse la voix d'un ton.",
        "Elle ? Je lui demande de qui il parle. Et fais des réponses un peu plus courtes, j'aime ce rythme." to
            "— De la Dormante, pardi.\n\nIl ne dit rien de plus. Il remonte son col de ciré jaune, et je comprends que je n'aurai pas mieux ce soir. Dehors, la marée a déjà mangé la route.",
        "On est coincés jusqu'au matin alors. Je cherche la porte numéro 7." to
            "Il y a six portes au rez-de-chaussée. Je les compte deux fois. Élias me suit des yeux, un bol de soupe entre ses trois doigts et sa paume.\n\n— La septième, elle est dessous, dit-il enfin. Sous l'eau, à cette heure.\n\nJe fais le tour quand même. Une réserve, une cuisine, le cagibi aux cordages, deux chambres et la porte du dehors. Aucune ne porte de numéro. Celle de Tobias est fermée. Je n'essaie pas de l'ouvrir. Pas ce soir. Je pose juste la main à plat sur le bois, et le bois est tiède, lui aussi.",
        "À quelle heure elle se découvre ?" to
            "— Quatre heures vingt. Dix minutes, pas plus.\n\nJe sens la montre battre contre ma cheville. Quand je la sors en cachette, derrière le poêle, elle indique quatre heures vingt. Il est à peine minuit.\n\nJe la remets dans ma botte. Élias n'a rien vu. Ou bien il a vu, et il ajoute ça à la liste des choses qu'il ne dira pas. Il lave son bol, il le retourne sur le torchon, il aligne la cuillère à côté. Dehors, l'eau cogne contre la porte, doucement, comme quelqu'un de poli.",
        "Je m'assois près du poêle et j'attends, sans dormir." to
            "Le poêle claque. Élias ronfle, ou fait semblant. Je garde la clé dans mon poing droit, la montre dans la botte, et je regarde la porte. À trois heures, quelqu'un frappe. Trois coups. Du côté de la mer.",
    )

    @Test
    fun aStorySurvivesItsCompaction() = runBlocking {
        val key = System.getenv("NANOGPT_API_KEY")
        assumeTrue("NANOGPT_API_KEY absent", !key.isNullOrBlank())
        val id = "nanogpt:" + (System.getenv("LIVE_MODEL") ?: "z-ai/glm-5.3-flash")
        val chats = FakeChatRepository()
        val settings = FakeSettings().apply {
            setApiKey(Provider.NANOGPT, key)
            setDefaultParams(GenParams(maxTokens = 8000, reasoningEffort = ReasoningEffort.LOW))
        }
        val models = FakeModelRepository().apply {
            list.value = listOf(ModelInfo(id, id, 200_000, false, true, reasoningEfforts = listOf("low", "high", "max")))
        }
        val base = System.getenv("NANOGPT_BASE_URL") ?: "https://nano-gpt.com/api"
        val http = OkHttpClient.Builder().readTimeout(180, TimeUnit.SECONDS).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = ChatEngineImpl(chats, models, settings, ProviderApis(mapOf(Provider.NANOGPT to NanoGptApiImpl(http, base))), scope)
        val errors = mutableListOf<EngineEvent>()
        scope.launch { engine.events.collect { errors += it } }
        val chat = chats.addChat(modelId = id, systemPrompt = "Tu es un narrateur. Tu écris en français, à la première personne, au présent.")
        var parent: String? = null
        for ((u, a) in turns) {
            parent = chats.add(chat, parent, Role.USER, u).id
            parent = chats.add(chat, parent, Role.ASSISTANT, a).id
        }

        suspend fun idle() = withTimeout(240_000) { engine.generatingChats.first { it.isNotEmpty() }; engine.generatingChats.first { it.isEmpty() } }
        engine.compact(chat)
        idle()
        assertTrue("$errors", errors.isEmpty())
        val c = chats.compactions.of(chat).single()
        engine.send(chat, "J'ouvre. Mais avant, je vérifie que j'ai bien la clé et la montre sur moi, et je repense à ce que j'ai promis.")
        idle()
        val next = chats.messages.values.last()
        // Second compactage: le nouveau resume part de l'ancien et doit garder les faits de la premiere heure.
        engine.compact(chat)
        idle()
        val merged = chats.compactions.of(chat).last()
        System.getenv("LIVE_REPORT")?.let {
            java.io.File(it).writeText(
                "[$id] ${c.kind}\n\n${c.summary}\n\n=== SUITE (${next.promptTokens} lus)\n\n${next.content}\n\n=== RECOMPACTAGE\n\n${merged.summary}\n",
            )
        }
        assertEquals("$errors", 2, chats.compactions.of(chat).size)
        assertEquals(CompactionKind.STORY, c.kind)
        for (s in listOf(c.summary.lowercase(), merged.summary.lowercase())) {
            for (fact in listOf("mira", "tobias", "élias", "corvan", "14 novembre", "botte gauche", "laiton", "7", "112|cent douze", "grande lampe", "dormante", "pardi", "présent", "première personne", "rêve", "deux doigts|trois doigts")) {
                assertTrue(fact, fact.split("|").any { it in s })
            }
        }
        val prose = turns.joinToString("\n") { it.second }.replace("’", "'")
        val quotes = Regex("[«“\"]\\s*([^»”\"]{25,}?)\\s*[»”\"]").findAll(c.summary.replace("’", "'")).map { it.groupValues[1].trim() }.toList()
        assertTrue("extraits recopies: $quotes", quotes.count { it.trim('.', ' ') in prose } >= 2)
        assertEquals("$errors", MessageStatus.COMPLETE, next.status)
        assertTrue("premiere personne", Regex("\\b(je|j'|j’|ma|mon)\\b", RegexOption.IGNORE_CASE).containsMatchIn(next.content))
    }
}
