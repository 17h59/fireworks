package app.fwchat.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.fwchat.domain.Provider
import app.fwchat.domain.detectProvider
import app.fwchat.domain.mayBecomeKnownKey
import kotlinx.coroutines.launch

/**
 * Saisie d'une clé API. Le service est reconnu au format de la clé; sinon il faut le choisir ([needsChoice]): une clé
 * n'est JAMAIS essayée auprès de plusieurs services, ce serait la confier à des tiers.
 *
 * @param chosen service choisi à la main, ou celui de la clé qu'on remplace; ignoré si le format est reconnu.
 */
data class KeyEntry(val key: String = "", val chosen: Provider? = null) {
    val detected: Provider? get() = detectProvider(key)
    val provider: Provider? get() = if (key.isBlank()) null else detected ?: chosen
    val needsChoice: Boolean get() = key.isNotBlank() && detected == null && !mayBecomeKnownKey(key)
}

/** Ligne discrète sous le champ: service reconnu et, s'il a déjà une clé, remplacement annoncé avant validation. */
fun keyEntryHint(entry: KeyEntry, withKey: Set<Provider>): String? {
    val provider = entry.provider ?: return null
    val replaces = provider in withKey
    return when {
        entry.detected != null && replaces -> "Clé ${provider.label} détectée : elle remplacera l'actuelle."
        entry.detected != null -> "Clé ${provider.label} détectée"
        replaces -> "Remplacera ta clé ${provider.label} actuelle."
        else -> null
    }
}

/**
 * Champ unique de clé API, partagé par l'accueil et les Réglages: coller, afficher/masquer, service détecté, et choix
 * du service seulement si le format est inconnu. Le bouton de validation appartient à l'appelant (actif quand
 * [KeyEntry.provider] n'est pas null).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiKeyField(
    entry: KeyEntry,
    onEntryChange: (KeyEntry) -> Unit,
    onSubmit: () -> Unit,
    enabled: Boolean,
    error: String?,
    withKey: Set<Provider>,
    modifier: Modifier = Modifier,
    /** Service de la clé qu'on remplace: pris par défaut si le format n'est pas reconnu (rien à choisir). */
    replacing: Provider? = null,
) {
    var visible by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // Toute modification du texte annule un choix manuel fait pour la clé précédente.
    fun changed(text: String) = onEntryChange(KeyEntry(text, replacing))

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val hint = keyEntryHint(entry, withKey)
        OutlinedTextField(
            value = entry.key,
            onValueChange = ::changed,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (replacing != null) "Nouvelle clé" else "Clé API") },
            singleLine = true,
            enabled = enabled,
            isError = error != null,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { if (entry.provider != null) onSubmit() }),
            trailingIcon = {
                if (entry.key.isEmpty()) {
                    IconButton(enabled = enabled, onClick = {
                        scope.launch {
                            val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.text?.toString()
                            if (!text.isNullOrBlank()) changed(text.trim())
                        }
                    }) { Icon(Icons.Filled.ContentPaste, contentDescription = "Coller") }
                } else {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(
                            if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (visible) "Masquer la clé" else "Afficher la clé",
                        )
                    }
                }
            },
            supportingText = (error ?: hint)?.let { { Text(it) } },
        )
        if (entry.needsChoice && replacing == null) {
            Text("Service non reconnu, choisis-le :", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Provider.entries.forEach { p ->
                    FilterChip(
                        selected = entry.chosen == p,
                        onClick = { onEntryChange(entry.copy(chosen = p)) },
                        enabled = enabled,
                        label = { Text(p.label) },
                    )
                }
            }
        }
    }
}
