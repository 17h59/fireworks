package app.fwchat.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fwchat.domain.WebTrace
import app.fwchat.domain.siteName

/** « Recherche : … », « Lecture : site » pendant la réponse. */
@Composable
internal fun StatusLine(status: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            status,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Ligne « N sources », dépliable en liens. */
@Composable
internal fun WebSources(messageId: String, web: WebTrace) {
    var open by rememberSaveable(messageId) { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val n = web.sources.size
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.clickable(onClickLabel = if (open) "Replier les sources" else "Afficher les sources") { open = !open }
                .heightIn(min = 48.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Language, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            Text(
                when (n) {
                    0 -> "Recherche sans résultat"
                    1 -> "1 source"
                    else -> "$n sources"
                },
                style = MaterialTheme.typography.labelLarge, color = color,
            )
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        if (open) {
            for (query in web.searches) {
                Text(
                    "« $query »",
                    style = MaterialTheme.typography.bodySmall, color = color,
                    modifier = Modifier.padding(start = 42.dp, end = 16.dp, bottom = 4.dp),
                )
            }
            for (source in web.sources) {
                Column(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Ouvrir la page") { runCatching { uriHandler.openUri(source.url) } }
                        .heightIn(min = 48.dp).padding(start = 42.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(source.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(siteName(source.url), style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
                }
            }
        }
    }
}

/** Avis unique, à la première activation. */
@Composable
internal fun WebNoticeDialog(onAccept: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recherche web") },
        text = {
            Text(
                "L'IA pourra chercher sur le web et lire des pages quand c'est utile. Les mots recherchés, choisis par elle, et " +
                    "l'adresse des pages passent par Exa (exa.ai), un service externe. Ta conversation ne lui est jamais envoyée.",
            )
        },
        confirmButton = { TextButton(onClick = onAccept) { Text("Activer") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}
