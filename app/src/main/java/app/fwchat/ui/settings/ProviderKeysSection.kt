package app.fwchat.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fwchat.domain.PlanInfo
import app.fwchat.domain.Provider
import app.fwchat.ui.common.ApiKeyField
import app.fwchat.ui.common.KeyEntry
import app.fwchat.ui.common.formatContext

/** Une clé enregistrée: service, « actif » et fin de la clé. Toucher la ligne permet de la remplacer ou de la supprimer. */
@Composable
internal fun SavedKeyRow(provider: Provider, active: Boolean, hint: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(provider.label, style = MaterialTheme.typography.bodyLarge)
        if (active) {
            Text("actif", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            hint ?: "••••",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Feuille du bas: ajout d'une clé ([replacing] null) ou remplacement/suppression d'une clé enregistrée. Reste ouverte
 * pendant la vérification et en cas de refus, pour corriger la saisie.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ApiKeySheet(
    replacing: Provider?,
    entry: KeyEntry,
    onEntryChange: (KeyEntry) -> Unit,
    withKey: Set<Provider>,
    validating: Boolean,
    error: String?,
    onSubmit: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (replacing != null) keyTitle(replacing) else "Ajouter une clé", style = MaterialTheme.typography.titleLarge)
            ApiKeyField(
                entry = entry,
                onEntryChange = onEntryChange,
                onSubmit = onSubmit,
                enabled = !validating,
                error = error,
                withKey = withKey,
                replacing = replacing,
            )
            Button(
                onClick = onSubmit,
                enabled = !validating && entry.provider != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                if (validating) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text(if (replacing != null || entry.provider in withKey) "Remplacer" else "Ajouter")
                }
            }
            if (replacing != null) {
                TextButton(
                    enabled = !validating,
                    onClick = onRemove,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Supprimer cette clé", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** Compte Featherless: plan, concurrence, contexte max, crédits éventuels, états de chargement et d'erreur. */
@Composable
internal fun PlanCard(plan: PlanInfo?, loading: Boolean, error: String?, onReload: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CardHeader(
                title = plan?.name?.ifBlank { null } ?: "Plan",
                loading = loading,
                refreshDescription = "Actualiser le plan",
                onRefresh = onReload,
            )
            if (error != null) {
                Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            } else if (plan == null && !loading) {
                Text("Plan indisponible.", style = MaterialTheme.typography.bodyMedium)
            }
            plan?.concurrency?.let { CardLine("Concurrence", "$it ${if (it > 1) "unités" else "unité"}") }
            plan?.maxContextLength?.let { ctx -> CardLine("Contexte max", formatContext(ctx) ?: ctx.toString()) }
            plan?.credits?.let { CardLine("Crédits", formatCredits(it)) }
        }
    }
}

/** En-tête commun des cartes de compte: titre, valeur éventuelle et bouton d'actualisation. */
@Composable
internal fun CardHeader(
    title: String,
    loading: Boolean,
    refreshDescription: String,
    onRefresh: () -> Unit,
    value: String? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (value != null) Text(value, style = MaterialTheme.typography.titleMedium)
        // Décalé pour que l'icône (20 dp dans 40) s'aligne sur le bord droit des valeurs.
        Column(Modifier.offset(x = 10.dp).size(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = refreshDescription, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
internal fun CardLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Crédits Featherless sans symbole monétaire: 12 -> « 12 », 12.5 -> « 12,5 ». */
fun formatCredits(v: Double): String =
    if (v == Math.floor(v) && v < 1e9) v.toLong().toString() else String.format(java.util.Locale.FRANCE, "%.2f", v)
