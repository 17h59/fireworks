package app.fwchat.domain

import kotlinx.coroutines.flow.StateFlow

/** Quota de tokens d'entrée de l'abonnement. Chaque champ null = inconnu. */
data class TokenQuota(val used: Long?, val limit: Long?, val remaining: Long?, val resetAtMs: Long?) {
    /** Part utilisée (0..1), null si inconnue. */
    val fraction: Float?
        get() = if (used != null && limit != null && limit > 0) (used.toDouble() / limit).toFloat().coerceIn(0f, 1f) else null
}

/** Abonnement NanoGPT (`GET /subscription/v1/usage`). */
data class SubscriptionInfo(
    val active: Boolean,
    /** null = quota non applicable à cet abonnement. */
    val weekly: TokenQuota?,
    val daily: TokenQuota?,
    /** La clé peut-elle payer à l'usage (solde) hors abonnement? null = inconnu. */
    val paidUsageAllowed: Boolean?,
)

data class AccountInfo(
    /** Solde réel (USD), null si illisible. */
    val balanceUsd: Double?,
    /** null = illisible. */
    val subscription: SubscriptionInfo?,
)

data class AccountState(
    val account: AccountInfo? = null,
    val loading: Boolean = false,
    /** Dernier échec, null si la dernière lecture a réussi. */
    val error: Throwable? = null,
)

/** Compte NanoGPT (lecture seule), affiché uniquement dans les Réglages. */
interface AccountRepository {
    val state: StateFlow<AccountState>
    /** Relit le compte; ne lève jamais (l'échec est dans [AccountState.error]). */
    suspend fun refresh()
}
