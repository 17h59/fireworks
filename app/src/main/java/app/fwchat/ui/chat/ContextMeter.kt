package app.fwchat.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import app.fwchat.domain.ContextEstimator
import app.fwchat.domain.Role
import app.fwchat.domain.TOKENS_PER_IMAGE
import app.fwchat.ui.common.formatContext
import app.fwchat.ui.common.formatInt
import app.fwchat.ui.common.formatTokens

/** Ce qu'affiche le compteur. [limit] 0 = contexte du modèle inconnu. */
@Immutable
internal data class MeterState(val tokens: Int, val estimated: Boolean, val limit: Int) {
    val fraction: Float? get() = if (limit > 0) (tokens.toDouble() / limit).toFloat().coerceIn(0f, 1f) else null
    val nearLimit: Boolean get() = (fraction ?: 0f) >= NEAR_LIMIT

    /** « ≈ 12,4k / 128k ». */
    val label: String
        get() = (if (estimated) "≈ " else "") + formatTokens(tokens) + (formatContext(limit)?.let { " / $it" } ?: " tokens")

    val percent: Int? get() = fraction?.let { Math.round(it * 100) }

    companion object {
        const val NEAR_LIMIT = 0.8f
    }
}

/** null = rien à montrer. Avec un message en cours de rédaction, le compteur annonce la requête à venir. */
internal fun contextMeter(ui: ChatUiState, draftChars: Int): MeterState? {
    val usage = ui.usage ?: return null
    val images = if (ui.vision == false) 0 else ui.draftImages.names.size
    val measured = usage.measured
    if (measured != null && draftChars == 0 && images == 0) return MeterState(measured, estimated = false, ui.contextLimit)
    val draft = ContextEstimator.tokens(draftChars, usage.charsPerToken) + images * TOKENS_PER_IMAGE
    return MeterState(usage.next + draft, estimated = true, ui.contextLimit)
}

@Composable
private fun MeterProgress(meter: MeterState, modifier: Modifier = Modifier) {
    val fraction = meter.fraction ?: return
    LinearProgressIndicator(
        progress = { fraction },
        modifier = modifier,
        color = if (meter.nearLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** Ligne fine sous les pastilles: part du contexte utilisée. */
@Composable
internal fun ContextMeterBar(meter: MeterState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = "Contexte utilisé : " + (if (meter.estimated) "environ " else "") + "${formatInt(meter.tokens)} tokens" +
        (if (meter.limit > 0) " sur ${formatInt(meter.limit)}." else ".")
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 32.dp).padding(horizontal = 16.dp)
            .clearAndSetSemantics {
                contentDescription = description
                onClick(label = "Voir le détail") { onClick(); true }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
    ) {
        if (meter.fraction != null) MeterProgress(meter, Modifier.weight(1f))
        Text(
            meter.label,
            style = MaterialTheme.typography.labelMedium,
            color = if (meter.nearLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContextSheet(ui: ChatUiState, meter: MeterState?, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ContextSheetContent(ui, meter)
    }
}

@Composable
internal fun ContextSheetContent(ui: ChatUiState, meter: MeterState?) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Contexte", style = MaterialTheme.typography.titleLarge)
        if (meter != null) {
            Text(
                (if (meter.estimated) "Environ " else "") + "${formatInt(meter.tokens)} tokens" +
                    (if (meter.limit > 0) " sur ${formatInt(meter.limit)} (${meter.percent} %)" else ", contexte du modèle inconnu"),
                style = MaterialTheme.typography.bodyLarge,
            )
            MeterProgress(meter, Modifier.fillMaxWidth())
        }
        ui.thread.lastOrNull { it.message.role == Role.ASSISTANT && it.message.promptTokens != null }?.message?.let { m ->
            DetailRow("Lus par la dernière réponse", formatInt(m.promptTokens ?: 0))
            val thinking = m.reasoningTokens?.takeIf { it > 0 }?.let { " (réflexion : ${formatInt(it)})" }.orEmpty()
            DetailRow("Écrits", formatInt(m.completionTokens ?: 0) + thinking)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
