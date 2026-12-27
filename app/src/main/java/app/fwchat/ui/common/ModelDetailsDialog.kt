package app.fwchat.ui.common

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.PlanInfo
import app.fwchat.domain.apiModelId
import app.fwchat.domain.shortModelName
import kotlinx.coroutines.launch

/** Fiche d'un modèle: nom et identifiant complets (jamais tronqués), puis l'essentiel. [model] null = plus dans la liste. */
@Composable
fun ModelDetailsDialog(id: String, model: ModelInfo?, plan: PlanInfo?, onSelect: () -> Unit, onDismiss: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    val apiId = apiModelId(id)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(model?.displayName ?: shortModelName(id), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer {
                    Text(apiId, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                }
                val strong = SpanStyle(color = MaterialTheme.colorScheme.onSurface)
                for (fact in modelFacts(id, model, plan)) {
                    Text(
                        buildAnnotatedString {
                            append(fact.label + " : ")
                            withStyle(strong) { append(fact.value) }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onSelect) { Text("Choisir") } },
        dismissButton = {
            TextButton(onClick = {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Modèle", apiId)))
                    copied = true
                }
            }) { Text(if (copied) "Copié" else "Copier l'identifiant") }
        },
    )
}
