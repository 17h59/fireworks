package app.fwchat.ui.common

import app.fwchat.domain.ModelInfo
import app.fwchat.domain.ModelFilter
import app.fwchat.domain.ModelPrice
import app.fwchat.domain.ModelPricing
import app.fwchat.domain.PlanInfo
import app.fwchat.domain.Provider
import app.fwchat.domain.apiModelId
import app.fwchat.domain.effectiveContextLength

/** Nombre maximal de lignes affichées dans le sélecteur (la liste Featherless en compte ~7 500). */
const val MODEL_LIST_LIMIT = 200

/** Page de résultats: au plus [MODEL_LIST_LIMIT] modèles à afficher et le nombre total de correspondances. */
data class ModelPage(val items: List<ModelInfo>, val total: Int) {
    val truncated: Boolean get() = total > items.size

    companion object {
        val Empty = ModelPage(emptyList(), 0)
    }
}

/**
 * Filtre pur (à appeler hors du thread principal): tous les mots de [query] doivent figurer dans l'id ou le nom
 * (insensible à la casse). L'ordre du dépôt est conservé; [ModelPage.total] compte toutes les correspondances.
 */
fun pageModels(
    models: List<ModelInfo>, query: String, limit: Int = MODEL_LIST_LIMIT, filter: ModelFilter = ModelFilter.ALL,
): ModelPage {
    val terms = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    if (terms.isEmpty() && filter == ModelFilter.ALL) {
        return ModelPage(if (models.size > limit) models.subList(0, limit) else models, models.size)
    }
    val out = ArrayList<ModelInfo>(minOf(limit, 64))
    var total = 0
    for (m in models) {
        val key = m.searchKey
        if (terms.all { it in key } && filter.accepts(m)) {
            if (out.size < limit) out += m
            total++
        }
    }
    return ModelPage(out, total)
}

/** Organisation (préfixe de l'id « org/nom ») d'un modèle Featherless ou NanoGPT; null pour Fireworks ou sans préfixe. */
fun modelOrg(m: ModelInfo): String? =
    if (m.provider == Provider.FIREWORKS) null else apiModelId(m.id).substringBeforeLast('/', "").ifEmpty { null }

/** Contexte utilisable formaté (« 32k »), null si inconnu. Borné par le plan pour Featherless. */
fun effectiveContextLabel(m: ModelInfo, plan: PlanInfo?): String? =
    formatContext(m.effectiveContextLength(if (m.provider == Provider.FEATHERLESS) plan else null))

/** Sous-texte d'une ligne du sélecteur: « organisation · Contexte 32k » (cadenas et hors plan sont gérés à part). */
fun modelSubtitle(m: ModelInfo, plan: PlanInfo?): String {
    val ctx = effectiveContextLabel(m, plan)?.let { "Contexte $it" } ?: "Contexte inconnu"
    val org = modelOrg(m)
    return if (org != null) "$org · $ctx" else ctx
}

const val GATED_HINT = "Connecte HuggingFace sur featherless.ai"
const val NOT_IN_PLAN_LABEL = "Hors de ton plan"
const val NOT_IN_SUBSCRIPTION_LABEL = "Hors abonnement"

fun offPlanLabel(m: ModelInfo): String =
    if (m.provider == Provider.NANOGPT) NOT_IN_SUBSCRIPTION_LABEL else NOT_IN_PLAN_LABEL

/** Avertissement à afficher quand on choisit un modèle verrouillé ou hors plan (l'API renverra l'erreur détaillée). */
fun modelWarning(m: ModelInfo?): String? = when {
    m == null -> null
    m.gated -> "Modèle verrouillé: connecte ton compte HuggingFace sur featherless.ai avant de l'utiliser."
    m.availableOnPlan == false && m.provider == Provider.NANOGPT ->
        "Ce modèle est hors de ton abonnement NanoGPT: l'envoi sera probablement refusé."
    m.availableOnPlan == false -> "Ce modèle est hors de ton plan Featherless: l'envoi sera probablement refusé."
    else -> null
}

/** Prix d'un modèle en clair, ou null s'il est inconnu (ou au forfait: Featherless). */
fun modelPriceLabel(m: ModelInfo): String? {
    val price: ModelPrice = m.price
        ?: (if (m.provider == Provider.FIREWORKS) ModelPricing.priceOf(m.id) else null) ?: return null
    fun usd(v: Double) = java.text.NumberFormat.getNumberInstance(java.util.Locale.FRANCE)
        .apply { minimumFractionDigits = 2; maximumFractionDigits = 3 }.format(v)
    return "${usd(price.inputPerM)} $ en entrée, ${usd(price.outputPerM)} $ en sortie (par million de tokens)"
}

/** Une ligne « libellé : valeur » de la fiche d'un modèle. */
data class ModelFact(val label: String, val value: String)

/** Fiche d'un modèle (appui long dans le sélecteur). [model] null = absent de la liste actuelle. */
fun modelFacts(id: String, model: ModelInfo?, plan: PlanInfo?): List<ModelFact> = buildList {
    add(ModelFact("Service", Provider.fromModelId(id).label))
    if (model == null) {
        add(ModelFact("État", "Indisponible dans la liste actuelle"))
        return@buildList
    }
    add(ModelFact("Contexte", effectiveContextLabel(model, plan) ?: "inconnu"))
    add(ModelFact("Images", if (model.supportsImageInput) "acceptées" else "non"))
    when {
        model.includedInPlan -> add(ModelFact("Coût", "inclus dans ton abonnement"))
        else -> modelPriceLabel(model)?.let { add(ModelFact("Coût", it)) }
    }
    model.concurrencyCost?.let { add(ModelFact("Coût de concurrence", it.toString())) }
    if (model.availableOnPlan == false) add(ModelFact("Accès", offPlanLabel(model).lowercase()))
    if (model.gated) add(ModelFact("Accès", "verrouillé, compte HuggingFace à connecter sur featherless.ai"))
    if (model.uncensored) {
        add(ModelFact("Censure", if (model.taggedUncensored) "non censuré" else "non censuré, d'après son nom"))
    }
}
