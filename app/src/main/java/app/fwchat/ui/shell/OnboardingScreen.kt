package app.fwchat.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fwchat.R
import app.fwchat.domain.Provider
import app.fwchat.ui.common.ApiKeyField
import app.fwchat.ui.common.KeyEntry
import app.fwchat.ui.theme.FwMark

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = viewModel(factory = OnboardingViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // rememberSaveable: la clé survit à la rotation, mais jamais écrite ailleurs que dans le Bundle d'état de l'activité.
    var key by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf<Provider?>(null) }
    val entry = KeyEntry(key, chosen)
    val submit = { entry.provider?.let { viewModel.submit(it, key) } ?: Unit }
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(state.done) {
        if (state.done) onDone()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        // verticalScroll donne une hauteur illimitée au contenu: on impose au moins la hauteur disponible
        // pour centrer verticalement quand il y a la place, tout en restant défilant avec le clavier.
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding)) {
            val minHeight = maxHeight
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = minHeight)
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                FwMark(size = 72.dp)
                Text(
                    text = stringResource(R.string.onboarding_title),
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = stringResource(R.string.onboarding_intro),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ApiKeyField(
                    entry = entry,
                    onEntryChange = {
                        key = it.key
                        chosen = it.chosen
                        viewModel.clearError()
                    },
                    onSubmit = submit,
                    enabled = !state.loading,
                    error = state.message,
                    withKey = emptySet(),
                )
                Button(
                    onClick = submit,
                    enabled = !state.loading && entry.provider != null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    if (state.loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(stringResource(R.string.onboarding_validate))
                    }
                }
                Column {
                    Text(
                        text = stringResource(R.string.onboarding_no_key),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow {
                        Provider.entries.forEach { p ->
                            TextButton(
                                onClick = { uriHandler.openUri("https://" + providerSiteName(p)) },
                                contentPadding = PaddingValues(end = 16.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(providerSiteName(p)) }
                        }
                    }
                }
            }
        }
    }
}

/** Site où créer une clé. */
internal fun providerSiteName(provider: Provider): String = when (provider) {
    Provider.FIREWORKS -> "fireworks.ai"
    Provider.FEATHERLESS -> "featherless.ai"
    Provider.NANOGPT -> "nano-gpt.com"
}
