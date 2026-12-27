package app.fwchat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fwchat.domain.AccountRepository
import app.fwchat.domain.Provider
import app.fwchat.domain.SubscriptionInfo
import app.fwchat.domain.TokenQuota
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Compte NanoGPT: abonnement et quota d'abord, solde ensuite. Relu à l'ouverture, au changement de mode et quand la
 * clé change ([keyHint]); [scope] (applicatif) laisse la lecture aller au bout si l'écran est quitté.
 */
@Composable
fun NanoGptAccountCard(repository: AccountRepository, scope: CoroutineScope, keyHint: String?, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsStateWithLifecycle()
    LaunchedEffect(repository, keyHint) { scope.launch { repository.refresh() } }

    OutlinedCard(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val account = state.account
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    subscriptionTitle(account?.subscription, loaded = account != null),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (state.loading) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = { scope.launch { repository.refresh() } }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Actualiser le compte", modifier = Modifier.size(20.dp))
                    }
                }
            }
            state.error?.let {
                Text(
                    describeNetworkError(it, Provider.NANOGPT),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            account?.subscription?.takeIf { it.active }?.let { sub ->
                sub.weekly?.let { Quota("Tokens d'entrée cette semaine", it) }
                sub.daily?.let { Quota("Tokens d'entrée aujourd'hui", it) }
            }
            Row(Modifier.fillMaxWidth()) {
                Text("Solde", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(account?.balanceUsd?.let(::formatUsd) ?: "—", style = MaterialTheme.typography.bodyLarge)
            }
            account?.subscription?.let(::paidUsageNote)?.let { Note(it) }
        }
    }
}

@Composable
private fun Quota(label: String, quota: TokenQuota) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        quota.fraction?.let { f -> LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth()) }
        Note(quotaSummary(quota))
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun subscriptionTitle(sub: SubscriptionInfo?, loaded: Boolean): String = when {
    !loaded -> "Abonnement"
    sub == null -> "Abonnement : état inconnu"
    sub.active -> "Abonnement actif"
    else -> "Pas d'abonnement actif"
}

/** « 26,7 M utilisés sur 60 M · reste 33,3 M · remise à zéro le 3 janv. »; les valeurs inconnues sont dites inconnues. */
internal fun quotaSummary(q: TokenQuota, zone: ZoneId = ZoneId.systemDefault()): String {
    val limit = q.limit?.let { " sur ${formatTokens(it)}" }.orEmpty()
    return listOfNotNull(
        q.used?.let { "${formatTokens(it)} utilisés$limit" } ?: "Utilisation inconnue$limit",
        q.remaining?.let { "reste ${formatTokens(it.coerceAtLeast(0))}" },
        q.resetAtMs?.let { "remise à zéro le " + RESET_FORMAT.format(Instant.ofEpochMilli(it).atZone(zone)) },
    ).joinToString(" · ")
}

internal fun paidUsageNote(sub: SubscriptionInfo): String? = when {
    sub.paidUsageAllowed != false -> null
    sub.active -> "Ta clé n'utilise que l'abonnement: les modèles hors abonnement sont refusés."
    else -> "Ta clé n'a pas le droit de dépenser ton solde."
}

/** Nombre de tokens compact: 950 -> « 950 », 26 700 000 -> « 26,7 M ». */
internal fun formatTokens(n: Long): String {
    fun one(v: Double) = String.format(Locale.FRANCE, "%.1f", v).removeSuffix(",0")
    return when {
        n < 1_000 -> n.toString()
        n < 999_950 -> one(n / 1e3) + " k"
        else -> one(n / 1e6) + " M"
    }
}

private val RESET_FORMAT = DateTimeFormatter.ofPattern("d MMM", Locale.FRANCE)
