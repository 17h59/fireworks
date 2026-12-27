package app.fwchat.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fwchat.AppContainer
import app.fwchat.BuildConfig
import app.fwchat.ui.common.CostBadge
import app.fwchat.ui.common.GenParamsEditor
import app.fwchat.ui.common.ModelPickerSheet
import app.fwchat.ui.common.PromptPickerSheet
import app.fwchat.ui.common.ProviderSegments
import app.fwchat.domain.ModelInfo
import app.fwchat.domain.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Écran de réglages: une seule page défilante, découpée en sections (clé API, modèle, prompt système,
 * paramètres de génération, sauvegarde, à propos). On n'en sort que vers la bibliothèque de prompts.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenPrompts: () -> Unit,
    onApiKeyRemoved: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    // Fournisseur dont le champ de clé est ouvert (nom de l'enum), null = aucun.
    var editingName by rememberSaveable { mutableStateOf<String?>(null) }
    val editingProvider = editingName?.let { n -> Provider.entries.firstOrNull { it.name == n } }
    var newKey by rememberSaveable { mutableStateOf("") }
    var keyVisible by rememberSaveable { mutableStateOf(false) }
    var removeName by rememberSaveable { mutableStateOf<String?>(null) }
    val removeProvider = removeName?.let { n -> Provider.entries.firstOrNull { it.name == n } }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var showPrompts by rememberSaveable { mutableStateOf(false) }
    var importUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var confirmReplaceAll by rememberSaveable { mutableStateOf(false) }

    val currentOnApiKeyRemoved by rememberUpdatedState(onApiKeyRemoved)
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SettingsEvent.Message -> {
                    snackbar.currentSnackbarData?.dismiss()
                    launch { snackbar.showSnackbar(event.text) }
                }
                SettingsEvent.KeyReplaced -> {
                    editingName = null
                    newKey = ""
                    keyVisible = false
                }
                SettingsEvent.ApiKeyRemoved -> currentOnApiKeyRemoved()
            }
        }
    }
    // Une modification de paramètres encore en attente de debounce est enregistrée en quittant l'écran.
    DisposableEffect(viewModel) { onDispose { viewModel.flushParams() } }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            viewModel.export { json ->
                withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("Impossible d'ouvrir le fichier de destination")
                    out.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
                }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importUri = uri
    }

    fun runImport(uri: Uri, replace: Boolean) {
        viewModel.import(
            read = {
                withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("Impossible d'ouvrir le fichier choisi")
                    input.bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
            },
            replace = replace,
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Réglages") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            // ------------------------------------------------------------ fournisseur et clés
            Section("Fournisseur") {
                ProviderSegments(
                    selected = state.activeProvider,
                    providersWithKey = state.providersWithKey,
                    onSelect = { p ->
                        if (p in state.providersWithKey) {
                            viewModel.selectProvider(p)
                        } else {
                            // Pas de clé: on ouvre directement le champ d'ajout.
                            newKey = ""
                            keyVisible = false
                            viewModel.clearKeyError()
                            editingName = p.name
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                for (provider in Provider.entries) {
                    val hasKey = provider in state.providersWithKey
                    ProviderKeyRow(
                        provider = provider,
                        active = provider == state.activeProvider,
                        hasKey = hasKey,
                        hint = state.keyHints[provider],
                        editing = editingProvider == provider,
                        validating = state.validatingKey && state.keyProvider == provider,
                        error = state.keyError.takeIf { state.keyProvider == provider },
                        newKey = newKey,
                        keyVisible = keyVisible,
                        onNewKeyChange = { newKey = it; viewModel.clearKeyError() },
                        onToggleVisible = { keyVisible = !keyVisible },
                        onStartEdit = {
                            newKey = ""
                            keyVisible = false
                            viewModel.clearKeyError()
                            editingName = provider.name
                        },
                        onCancel = {
                            editingName = null
                            newKey = ""
                            keyVisible = false
                            viewModel.clearKeyError()
                        },
                        onPaste = {
                            scope.launch {
                                val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.text?.toString()
                                if (!text.isNullOrBlank()) {
                                    newKey = text.trim()
                                    viewModel.clearKeyError()
                                }
                            }
                        },
                        onSubmit = { viewModel.replaceKey(provider, newKey) },
                        onRemove = { removeName = provider.name },
                    )
                }
            }

            SectionDivider()

            // ------------------------------------------------------------ modèle par défaut
            val defaultModelInfo = remember(state.models, state.defaultModelId) {
                state.models.firstOrNull { it.id == state.defaultModelId }
            }
            Section("Modèle par défaut (${state.activeProvider.label})") {
                ClickableRow(
                    title = modelSummary(state.defaultModelId, state.models, state.plan),
                    subtitle = "Utilisé pour les nouveaux chats",
                    onClick = { showModels = true },
                    costModelId = state.defaultModelId?.takeIf { state.activeProvider != Provider.FEATHERLESS },
                    costModel = defaultModelInfo,
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = viewModel::refreshModels,
                        enabled = !state.refreshingModels,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        if (state.refreshingModels) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("  Rechargement…")
                        } else {
                            Text("Recharger la liste des modèles")
                        }
                    }
                }
                Text(
                    modelCountLabel(state.models.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            SectionDivider()

            when (state.activeProvider) {
              Provider.FIREWORKS -> {
                // -------------------------------------------------------- dépenses et crédit (Fireworks seulement)
                Section("Dépenses & crédit") {
                    BillingCard(billing = container.billing, scope = container.appScope)
                }
              }
              Provider.NANOGPT -> Section("Compte NanoGPT") {
                  NanoGptAccountCard(
                      repository = container.nanoGptAccount,
                      scope = container.appScope,
                      keyHint = state.keyHints[Provider.NANOGPT],
                  )
              }
              Provider.FEATHERLESS -> {
                // -------------------------------------------------------- plan Featherless
                Section("Plan Featherless") {
                    PlanCard(
                        plan = state.plan,
                        loading = state.planLoading,
                        error = state.planError,
                        onReload = viewModel::loadPlan,
                    )
                }
              }
            }

            SectionDivider()

            // ------------------------------------------------------------ prompt système par défaut
            Section("Prompt système par défaut") {
                ClickableRow(
                    title = promptLabel(state.defaultPromptId, state.prompts),
                    subtitle = "Copié dans chaque nouveau chat",
                    onClick = { showPrompts = true },
                )
                TextButton(
                    onClick = onOpenPrompts,
                    modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp),
                ) { Text("Gérer mes prompts système") }
            }

            SectionDivider()

            // ------------------------------------------------------------ paramètres de génération
            Section("Paramètres de génération") {
                Text(
                    "Appliqués à toutes tes conversations.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                val params = state.params
                if (params != null) {
                    GenParamsEditor(
                        params = params,
                        onChange = viewModel::onParamsChange,
                        modelId = state.defaultModelId,
                        reasoningEfforts = defaultModelInfo?.reasoningEfforts,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            SectionDivider()

            // ------------------------------------------------------------ sauvegarde
            Section("Sauvegarde") {
                Text(
                    "Tout est stocké uniquement sur ton téléphone ; la sauvegarde n'inclut pas ta clé API.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                val busy = state.backupOp != null
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                    Text(
                        if (state.backupOp == BackupOp.EXPORTING) "Export en cours…" else "Import en cours…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = { exportLauncher.launch(backupFileName(LocalDate.now())) },
                    ) { Text("Exporter mes données") }
                    OutlinedButton(
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                    ) { Text("Importer une sauvegarde") }
                }
            }

            SectionDivider()

            // ------------------------------------------------------------ à propos
            Section("À propos") {
                Text(
                    "FW Chat, version ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Text(
                    "Application locale pour Fireworks AI, Featherless et NanoGPT. Aucune donnée ne quitte ton téléphone hormis les requêtes d'inférence.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
    }

    // ------------------------------------------------------------------ feuilles et dialogues

    if (showModels) {
        ModelPickerSheet(
            models = state.models,
            selectedId = state.defaultModelId,
            activeProvider = state.activeProvider,
            providersWithKey = state.providersWithKey,
            plan = state.plan,
            onSelect = { id ->
                viewModel.setDefaultModel(id)
                showModels = false
            },
            onSwitchProvider = viewModel::selectProvider,
            onAddKey = { p ->
                showModels = false
                newKey = ""
                keyVisible = false
                viewModel.clearKeyError()
                editingName = p.name
            },
            onRefresh = viewModel::refreshModelsForSheet,
            onDismiss = { showModels = false },
        )
    }
    if (showPrompts) {
        PromptPickerSheet(
            prompts = state.prompts,
            selectedId = state.defaultPromptId,
            onSelect = { id ->
                viewModel.setDefaultPrompt(id)
                showPrompts = false
            },
            onDismiss = { showPrompts = false },
        )
    }
    if (removeProvider != null) {
        AlertDialog(
            onDismissRequest = { removeName = null },
            title = { Text("Supprimer la clé ${removeProvider.label} ?") },
            text = {
                Text(
                    "La clé sera effacée de ce téléphone. Tes conversations restent intactes. " +
                        removeKeyConsequence(removeProvider, state.activeProvider, state.providersWithKey),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        removeName = null
                        viewModel.removeKey(removeProvider)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { removeName = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Annuler")
                }
            },
        )
    }
    val pendingImport = importUri
    if (pendingImport != null && !confirmReplaceAll) {
        AlertDialog(
            onDismissRequest = { importUri = null },
            title = { Text("Importer une sauvegarde") },
            text = {
                Text(
                    "Fusionner ajoute les chats et prompts du fichier à ceux de ton téléphone " +
                        "(ceux qui existent déjà sont conservés tels quels). " +
                        "Remplacer tout efface d'abord toutes tes données actuelles.",
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        onClick = {
                            importUri = null
                            runImport(pendingImport, replace = false)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Fusionner") }
                    TextButton(
                        onClick = { confirmReplaceAll = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Remplacer tout", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { importUri = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Annuler")
                    }
                }
            },
        )
    }
    if (pendingImport != null && confirmReplaceAll) {
        AlertDialog(
            onDismissRequest = { confirmReplaceAll = false; importUri = null },
            title = { Text("Tout remplacer ?") },
            text = {
                Text(
                    "Tous tes chats et tes prompts système actuels seront supprimés définitivement " +
                        "et remplacés par le contenu du fichier. Si tu n'as pas de sauvegarde récente, " +
                        "exporte tes données d'abord.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmReplaceAll = false
                        importUri = null
                        runImport(pendingImport, replace = true)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Tout remplacer", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmReplaceAll = false; importUri = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Annuler") }
            },
        )
    }
}

// ---------------------------------------------------------------------- composants locaux

/** Ce qui se passe après la suppression de la clé de [target] (affiché dans la confirmation). */
internal fun removeKeyConsequence(target: Provider, active: Provider, withKey: Set<Provider>): String {
    val other = withKey.firstOrNull { it != target }
    return when {
        other == null -> "Il faudra saisir une clé pour continuer à discuter."
        target == active -> "Le mode ${other.label} sera activé."
        else -> "Le mode ${active.label} reste actif."
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        content()
    }
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ClickableRow(title: String, subtitle: String, onClick: () -> Unit, costModelId: String? = null, costModel: ModelInfo? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
                if (costModelId != null) {
                    androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                    if (costModel != null) CostBadge(costModel) else CostBadge(costModelId)
                }
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
