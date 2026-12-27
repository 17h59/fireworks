package app.fwchat.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import app.fwchat.domain.Provider

/** Libellé accessible d'un segment: « Fireworks, sélectionné » / « Featherless, sans clé ». */
fun providerSegmentDescription(provider: Provider, selected: Boolean, hasKey: Boolean): String =
    provider.label + when {
        !hasKey -> ", sans clé"
        selected -> ", sélectionné"
        else -> ""
    }

/**
 * Segment des fournisseurs: change de mode d'un geste. Pas d'icône de sélection et texte qui rétrécit au besoin: les
 * trois noms tiennent sur une ligne sur un petit téléphone, même avec une grande police système.
 * [onSelect] reçoit aussi les fournisseurs sans clé.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderSegments(
    selected: Provider,
    providersWithKey: Set<Provider>,
    onSelect: (Provider) -> Unit,
    modifier: Modifier = Modifier,
) {
    val all = Provider.entries
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        all.forEachIndexed { index, provider ->
            val isSelected = provider == selected
            val hasKey = provider in providersWithKey
            SegmentedButton(
                selected = isSelected,
                onClick = { onSelect(provider) },
                shape = SegmentedButtonDefaults.itemShape(index, all.size),
                modifier = Modifier.semantics { contentDescription = providerSegmentDescription(provider, isSelected, hasKey) },
                icon = {},
            ) {
                val content = LocalContentColor.current
                BasicText(
                    provider.label,
                    style = LocalTextStyle.current,
                    color = { content },
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = LocalTextStyle.current.fontSize, stepSize = 0.5.sp),
                )
            }
        }
    }
}
