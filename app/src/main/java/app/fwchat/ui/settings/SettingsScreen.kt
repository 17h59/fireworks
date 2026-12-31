package app.fwchat.ui.settings

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fwchat.BuildConfig
import app.fwchat.ui.common.CostBadge
import app.fwchat.ui.common.GenParamsSheet
import app.fwchat.ui.common.KeyEntry
import app.fwchat.ui.common.ModelPickerSheet
import app.fwchat.ui.common.PromptPickerSheet
import app.fwchat.ui.common.ProviderSegments
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Add
import app.fwchat.domain.AccountRepository
import app.fwchat.domain.BillingRepository
import app.fwchat.domain.ModelInfo
import kotlinx.coroutines.CoroutineScope
import app.fwchat.domain.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Écran de réglages: une seule page défilante et courte (clés, compte actif, nouveaux chats, conversations,
 * sauvegarde); les choix s'ouvrent dans une feuille du bas. On n'en sort que vers la bibliothèque de prompts.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    billing: BillingRepository,
    account: AccountRepository,
    /** Scope applicatif: une lecture de compte va au bout même si l'écran est quitté. */
    appScope: CoroutineScope,
    onBack: () -> Unit,
    onOpenPrompts: () -> Unit,
    onApiKeyRemoved: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    // Feuille de clé ouverte: ajout, ou clé enregistrée touchée ([editingName], nom de l'enum).
    var showKeySheet by rememberSaveable { mutableStateOf(false) }
    var editingName by rememberSaveable { mutableStateOf<String?>(null) }
    val editingProvider = editingName?.let { n -> Provider.entries.firstOrNull { it.name == n } }
    var keyText by rememberSaveable { mutableStateOf("") }
    var keyChosen by rememberSaveable { mutableStateOf<Provider?>(null) }
    var removeName by rememberSaveable { mutableStateOf<String?>(null) }
    val removeProvider = removeName?.let { n -> Provider.entries.firstOrNull { it.name == n } }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var showParams by rememberSaveable { mutableStateOf(false) }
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
                    showKeySheet = false
                    keyText = ""
                }
                SettingsEvent.ApiKeyRemoved -> currentOnApiKeyRemoved()
            }
        }
    }
    // Une modification de paramètres encore en attente de debounce est enregistrée en quittant l'écran.
    DisposableEffect(viewModel) { onDispose { viewModel.flushParams() } }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            viewModel.export {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("Impossible d'ouvrir le fichier de destination")
                }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importUri = uri
    }

    fun runImport(uri: Uri, replace: Boolean) {
        viewModel.import(
            open = {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri) ?: error("Impossible d'ouvrir le fichier choisi")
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
        val defaultModelInfo = remember(state.models, state.defaultModelId) {
            state.models.firstOrNull { it.id == state.defaultModelId }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            // ------------------------------------------------------------ clés API
            fun openKeySheet(provider: Provider?) {
                keyText = ""
                keyChosen = provider
                editingName = provider?.name
                viewModel.clearKeyError()
                showKeySheet = true
            }
            Section("Clés API") {
                ProviderSegments(
                    selected = state.activeProvider,
                    providersWithKey = state.providersWithKey,
                    onSelect = viewModel::selectProvider,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Provider.entries.filter { it in state.providersWithKey }.forEach { provider ->
                    SavedKeyRow(
                        provider = provider,
                        active = provider == state.activeProvider,
                        hint = state.keyHints[provider],
                        onClick = { openKeySheet(provider) },
                    )
                }
                TextButton(
                    onClick = { openKeySheet(null) },
                    modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text("Ajouter une clé", Modifier.padding(start = 8.dp))
                }
            }

            // ------------------------------------------------------------ compte du fournisseur actif
            if (state.hasApiKey) {
                Section("Compte ${state.activeProvider.label}") {
                    when (state.activeProvider) {
                        Provider.FIREWORKS -> BillingCard(billing = billing, scope = appScope)
                        Provider.NANOGPT -> NanoGptAccountCard(
                            repository = account,
                            scope = appScope,
                            keyHint = state.keyHints[Provider.NANOGPT],
                        )
                        Provider.FEATHERLESS -> PlanCard(
                            plan = state.plan,
                            loading = state.planLoading,
                            error = state.planError,
                            onReload = viewModel::loadPlan,
                        )
                    }
                }
            }

            // ------------------------------------------------------------ chats
            Section("Chats") {
                SettingRow(
                    label = "Modèle par défaut",
                    value = modelSummary(state.defaultModelId, state.models, state.plan),
                    onClick = { showModels = true },
                    costModelId = state.defaultModelId?.takeIf { state.activeProvider != Provider.FEATHERLESS },
                    costModel = defaultModelInfo,
                )
                SettingRow(
                    label = "Prompt système par défaut",
                    value = promptLabel(state.defaultPromptId, state.prompts),
                    onClick = { showPrompts = true },
                )
                SettingRow(label = "Mes prompts système", onClick = onOpenPrompts)
                SettingRow(label = "Paramètres de génération", onClick = { showParams = true })
                BackgroundRow()
            }

            // ------------------------------------------------------------ sauvegarde
            Section("Sauvegarde") {
                Text(
                    "Chats et prompts, sans tes clés API.",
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
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = { exportLauncher.launch(backupFileName(LocalDate.now())) },
                    ) { Text("Exporter") }
                    OutlinedButton(
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                    ) { Text("Importer") }
                }
            }

            // ------------------------------------------------------------ à propos
            Text(
                "FW Chat ${BuildConfig.VERSION_NAME} · Tout reste sur ton téléphone, sauf les messages envoyés au service choisi.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
            )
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
            filter = state.modelFilter,
            onFilter = viewModel::setModelFilter,
            onSelect = { id ->
                viewModel.setDefaultModel(id)
                showModels = false
            },
            onSwitchProvider = viewModel::selectProvider,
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
    if (showParams) {
        state.params?.let { params ->
            GenParamsSheet(
                params = params,
                onChange = viewModel::onParamsChange,
                modelId = state.defaultModelId,
                reasoningEfforts = state.models.firstOrNull { it.id == state.defaultModelId }?.reasoningEfforts,
                onDismiss = {
                    viewModel.flushParams()
                    showParams = false
                },
            )
        }
    }
    if (showKeySheet) {
        val entry = KeyEntry(keyText, keyChosen)
        ApiKeySheet(
            replacing = editingProvider,
            entry = entry,
            onEntryChange = {
                keyText = it.key
                keyChosen = it.chosen
                viewModel.clearKeyError()
            },
            withKey = state.providersWithKey,
            validating = state.validatingKey,
            error = state.keyError,
            onSubmit = { entry.provider?.let { viewModel.replaceKey(it, keyText, activate = editingProvider == null) } },
            onRemove = {
                showKeySheet = false
                removeName = editingName
            },
            onDismiss = {
                showKeySheet = false
                keyText = ""
                viewModel.clearKeyError()
            },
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
        target == active -> "${other.label} deviendra actif."
        else -> "${active.label} reste actif."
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

/** Ligne cliquable: libellé et, dessous, la valeur actuelle éventuelle. */
/** Exemption de l'économie de batterie: sans elle, certains téléphones coupent l'app malgré le service. */
@SuppressLint("BatteryLife") // hors Play Store, à la demande de l'utilisateur
@Composable
private fun BackgroundRow() {
    val context = LocalContext.current
    fun allowed() = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    var exempt by remember { mutableStateOf(allowed()) }
    // Relu au retour de la fenêtre système.
    LifecycleResumeEffect(Unit) {
        exempt = allowed()
        onPauseOrDispose { }
    }
    SettingRow(
        label = "Réponses en arrière-plan",
        value = if (exempt) "Sans restriction de batterie" else "La batterie peut les couper : touche pour autoriser",
        onClick = {
            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            for (intent in if (exempt) listOf(list) else listOf(direct, list)) {
                try {
                    context.startActivity(intent)
                    break
                } catch (e: ActivityNotFoundException) {
                    // Écran absent sur ce téléphone: on essaie le suivant.
                }
            }
        },
    )
}

@Composable
private fun SettingRow(
    label: String,
    onClick: () -> Unit,
    value: String? = null,
    costModelId: String? = null,
    costModel: ModelInfo? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (value != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (costModelId != null) {
                        Spacer(Modifier.width(6.dp))
                        if (costModel != null) CostBadge(costModel) else CostBadge(costModelId)
                    }
                }
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
