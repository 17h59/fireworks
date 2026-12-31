package app.fwchat.ui.chat

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fwchat.AppContainer
import app.fwchat.ui.common.GenParamsSheet
import app.fwchat.domain.MAX_IMAGES_PER_MESSAGE
import app.fwchat.domain.AsideText
import app.fwchat.domain.costDescription
import app.fwchat.domain.effectiveContextLength
import app.fwchat.domain.Provider
import app.fwchat.domain.shortModelName
import app.fwchat.ui.common.CostBadge
import app.fwchat.ui.markdown.LocalSelectText
import app.fwchat.ui.markdown.SelectionRequest
import app.fwchat.ui.markdown.TextSelection
import app.fwchat.ui.markdown.clearsSelectionOutside
import app.fwchat.ui.common.ModelPickerSheet
import app.fwchat.ui.common.PromptPickerSheet
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Écran de chat. [chatId] null = nouveau chat (brouillon en mémoire, créé en base au 1er envoi).
 * [onChatCreated] est appelé au 1er envoi d'un brouillon et après un fork: la coque navigue vers `chat/{id}`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    container: AppContainer,
    chatId: String?,
    onOpenDrawer: () -> Unit,
    onChatCreated: (String) -> Unit,
    onOpenSettings: () -> Unit,
    /** Ouvre un nouveau chat vide (bouton « + » de la barre du haut, masqué sur un brouillon). */
    onNewChat: () -> Unit = {},
    /** Ouvre la bibliothèque de prompts système (raccourci depuis la feuille de choix du prompt). */
    onOpenPrompts: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val factory = remember(container, chatId) {
        viewModelFactory {
            initializer {
                ChatViewModel(
                    chats = container.chats,
                    prompts = container.prompts,
                    settings = container.settings,
                    models = container.models,
                    engine = container.engine,
                    chatId = chatId,
                    appScope = container.appScope,
                    imageStore = container.images,
                    planner = container.imagePlanner,
                )
            }
        }
    }
    val vm: ChatViewModel = viewModel(key = chatId ?: "chat-draft", factory = factory)
    val ui by vm.state.collectAsStateWithLifecycle()
    // On passe le State lui-même (sans le lire ici): seuls les items du message en cours le lisent.
    val streaming = vm.streaming.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showEdits by rememberSaveable { mutableStateOf(false) }
    val editBatches by vm.editBatches.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val following = rememberSaveable { mutableStateOf(true) }

    // Brouillon de saisie: jamais plus de 50 000 caractères dans le Bundle (TransactionTooLargeException au
    // onSaveInstanceState); au-delà, la copie du ViewModel prend le relais (rotation) — pas la mort du processus.
    var draftText by rememberSaveable(stateSaver = BoundedTextSaver) { mutableStateOf(vm.draftBackup) }
    fun setDraft(text: String) {
        draftText = text
        vm.draftBackup = text
    }
    // Images du brouillon: seuls les noms de fichiers sont sauvegardés (mort du processus).
    var savedImages by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(vm) {
        val images = vm.images ?: return@LaunchedEffect
        images.restore(savedImages)
        images.state.collect { savedImages = it.names }
    }
    val bitmaps = remember(container) { ImageBitmaps(container.images) }
    var viewerImages by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var viewerStart by rememberSaveable { mutableStateOf(0) }
    fun openImage(names: List<String>, index: Int) {
        viewerStart = index
        viewerImages = names
    }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES_PER_MESSAGE),
    ) { uris -> vm.images?.add(uris.map { it.toString() }, sortByName = false) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.images?.add(uris.map { it.toString() }, sortByName = true)
    }
    var showModels by rememberSaveable { mutableStateOf(false) }
    var showPrompts by rememberSaveable { mutableStateOf(false) }
    var showParams by rememberSaveable { mutableStateOf(false) }
    var showPromptText by rememberSaveable { mutableStateOf(false) }
    var showContext by rememberSaveable { mutableStateOf(false) }
    var showSummary by rememberSaveable { mutableStateOf(false) }
    var showWebNotice by rememberSaveable { mutableStateOf(false) }
    var showRename by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var deleteTarget by rememberSaveable { mutableStateOf<String?>(null) }

    fun toast(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    fun copy(text: String, confirmation: String) {
        toast(if (copyToClipboard(context, text)) confirmation else "Copie impossible (texte trop volumineux ?)")
    }

    // Notifications (service de premier plan « Réponse en cours… »): demandées UNE fois, au premier envoi; ne bloque jamais l'envoi.
    val uiPrefs = remember(context) { context.getSharedPreferences("fwchat_ui", Context.MODE_PRIVATE) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun askNotificationPermissionOnce() {
        try {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            val asked = uiPrefs.getBoolean(PREF_NOTIFICATION_ASKED, false)
            if (!shouldAskNotificationPermission(granted, asked)) return
            uiPrefs.edit().putBoolean(PREF_NOTIFICATION_ASKED, true).apply() // refus mémorisé: jamais en boucle
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (e: Exception) {
            // la notification est un confort: ne jamais gêner l'envoi
        }
    }

    val currentOnChatCreated by rememberUpdatedState(onChatCreated)
    val currentOnOpenSettings by rememberUpdatedState(onOpenSettings)

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is ChatUiEvent.OpenChat -> {
                    // Brouillon: le chat est créé pour de bon, le texte peut partir (jamais avant: createChat peut échouer).
                    if (event.fromDraft) setDraft("")
                    currentOnChatCreated(event.chatId)
                }
                is ChatUiEvent.CopyText -> copy(event.text, event.confirmation)
                is ChatUiEvent.Notice -> toast(event.message)
                ChatUiEvent.ScrollToBottom -> {
                    following.value = true
                    listState.scrollToBottom()
                }
            }
        }
    }

    LaunchedEffect(vm) {
        vm.engineNotices.collect { notice ->
            scope.launch {
                when (notice) {
                    EngineNotice.Unauthorized -> {
                        val result = snackbar.showSnackbar(
                            message = "Clé API invalide",
                            actionLabel = "Réglages",
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) currentOnOpenSettings()
                    }
                    is EngineNotice.Message -> snackbar.showSnackbar(notice.text)
                }
            }
        }
    }

    val callbacks = remember(vm) {
        MessageCallbacks(
            onCopy = { text -> copy(text, "Copié") },
            onStartEdit = { id ->
                following.value = false
                vm.startEdit(id)
            },
            onCancelEdit = vm::cancelEdit,
            onSaveEdit = vm::saveEdit,
            onSendEdit = { id, text, images ->
                following.value = true
                vm.sendEdit(id, text, images)
            },
            onRegenerate = { id ->
                following.value = true
                vm.regenerate(id)
            },
            onRetry = { id ->
                following.value = true
                vm.retry(id)
            },
            onFork = vm::fork,
            onDelete = { id -> deleteTarget = id },
            onSibling = vm::selectSibling,
            onThinkingToggle = vm::toggleThinking,
            onThinkingShowAll = vm::showAllThinking,
            onThinkingShrink = vm::shrinkThinking,
            onOpenSettings = { currentOnOpenSettings() },
            onOpenModels = { showModels = true },
            onOpenParams = { showParams = true },
            onOpenImage = ::openImage,
            onOpenCompaction = { showSummary = true },
        )
    }

    // Premier positionnement en bas d'un chat existant: la liste reste invisible tant qu'elle n'y est pas
    // (sinon on verrait le début de la conversation une frame avant le défilement).
    var positioned by remember(chatId) { mutableStateOf(false) }
    LaunchedEffect(ui.loaded, ui.thread.isEmpty()) {
        if (!ui.loaded) return@LaunchedEffect
        if (ui.thread.isNotEmpty() && following.value) {
            snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > 0 }
            listState.scrollToBottom()
        }
        positioned = true
    }
    val editing = ui.editingMessageId != null
    val imageActions = remember(photoPicker, filePicker) {
        ImageActions(
            onPhotos = {
                try {
                    photoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly, isOrderedSelection = true),
                    )
                } catch (e: ActivityNotFoundException) {
                    toast("Aucune galerie disponible sur ce téléphone.")
                }
            },
            onFiles = {
                try {
                    filePicker.launch(arrayOf("image/*"))
                } catch (e: ActivityNotFoundException) {
                    toast("Aucun sélecteur de fichiers disponible sur ce téléphone.")
                }
            },
        )
    }
    // Retour pendant une édition: annule l'édition (au lieu de quitter le chat).
    BackHandler(enabled = editing) { vm.cancelEdit() }


    val selectText = remember(vm) { { request: SelectionRequest -> vm.selection.value = request } }

    val textSelection = remember(chatId) { TextSelection() }
    // Le suivi du bas attend pendant une sélection: le bouton aussi doit alors se montrer.
    val showDownButton by remember(textSelection) {
        derivedStateOf { (!following.value || textSelection.active) && listState.canScrollForward }
    }

    Scaffold(
        modifier = modifier.clearsSelectionOutside(textSelection),
        containerColor = MaterialTheme.colorScheme.background,
        // Les insets du bas (clavier, barre de navigation) sont gérés par le composer lui-même.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                title = {
                    // Chat existant pas encore chargé: titre vide (pas de « Nouveau chat » trompeur le temps d'un chargement).
                    val titleText = if (!ui.isDraft && !ui.loaded) "" else ui.title.ifBlank { "Nouveau chat" }
                    Box(
                        Modifier.heightIn(min = 48.dp).then(
                            if (ui.isDraft) Modifier else Modifier.clickable(onClickLabel = "Renommer le chat") {
                                showRename = true
                            },
                        ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(text = titleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onOpenDrawer) {
                        Icon(Icons.Filled.Menu, contentDescription = "Ouvrir le menu")
                    }
                },
                actions = {
                    if (!ui.isDraft) {
                        IconButton(onClick = onNewChat) {
                            Icon(Icons.Outlined.Add, contentDescription = "Nouveau chat")
                        }
                    }
                    IconButton(onClick = { showParams = true }) {
                        Icon(Icons.Outlined.Tune, contentDescription = "Paramètres de génération")
                    }
                    if (!ui.isDraft) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Plus d'actions")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Renommer") },
                                    onClick = {
                                        menuOpen = false
                                        showRename = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copier toute la conversation") },
                                    onClick = {
                                        menuOpen = false
                                        vm.copyConversation()
                                    },
                                )
                                UndoEditsMenuItem(editBatches) {
                                    menuOpen = false
                                    showEdits = true
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalImageBitmaps provides bitmaps, LocalSelectText provides selectText) {
            Column(Modifier.padding(padding).fillMaxSize()) {
                // Paysage: encoche et barres système sur les côtés (le composer gère les siens).
                val sideInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                ChatPills(
                    ui = ui,
                    onModel = { showModels = true },
                    onPrompt = { if (ui.promptLocked) showPromptText = true else showPrompts = true },
                    modifier = Modifier.windowInsetsPadding(sideInsets),
                )
                contextMeter(ui, draftText.length)?.let {
                    ContextMeterBar(it, onClick = { showContext = true }, modifier = Modifier.windowInsetsPadding(sideInsets))
                }
                Box(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(sideInsets)) {
                    if (ui.loadError) {
                        Text(
                            "Impossible d'afficher ce chat.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        )
                    } else if (ui.notFound) {
                        Text(
                            "Cette conversation n'existe plus.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        )
                    } else {
                        MessageList(
                            ui = ui,
                            streaming = streaming,
                            callbacks = callbacks,
                            listState = listState,
                            following = following,
                            modifier = Modifier.fillMaxSize().alpha(if (positioned) 1f else 0f),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                            selection = textSelection,
                        )
                        if (ui.thread.isEmpty() && ui.loaded) {
                            EmptyState(ui, Modifier.align(Alignment.Center))
                        }
                    }
                    ScrollDownButton(
                        visible = showDownButton,
                        onClick = {
                            following.value = true
                            scope.launch { listState.scrollToBottom() }
                        },
                        modifier = Modifier.align(Alignment.BottomEnd),
                    )
                    // Le bouton ↓ occupe le coin bas-droit: le snackbar passe au-dessus tant qu'il est visible.
                    val snackbarLift by animateDpAsState(if (showDownButton) 64.dp else 0.dp, label = "snackbar-lift")
                    SnackbarHost(snackbar, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = snackbarLift))
                }
                val asideQuestion = AsideText.question(draftText)
                if (editing) {
                    // Édition en cours: pas de champ de saisie; on garde juste la marge du clavier / de la barre de navigation.
                    Spacer(Modifier.fillMaxWidth().imePadding().navigationBarsPadding())
                } else Composer(
                    text = draftText,
                    onTextChange = ::setDraft,
                    generating = ui.generating,
                    sendEnabled = if (asideQuestion != null) ui.loaded && !ui.notFound && ui.modelId != null else (draftText.isNotBlank() || ui.draftImages.names.isNotEmpty()) && ui.imagesSendable &&
                        !ui.generating && (if (ui.isDraft) ui.loaded else ui.canSend),
                    onSend = {
                        if (asideQuestion != null) {
                            vm.openAside(asideQuestion)
                            setDraft("")
                            return@Composer
                        }
                        askNotificationPermissionOnce()
                        val accepted = vm.send(draftText)
                        // Brouillon: le champ n'est vidé qu'à la création effective du chat (OpenChat), pas avant.
                        if (clearsDraftImmediately(ui.isDraft, accepted)) setDraft("")
                        if (accepted) following.value = true
                    },
                    onStop = vm::stop,
                    images = ui.draftImages,
                    imageActions = if (ui.vision == true) imageActions else null,
                    notes = compactionNotes(ui) + imageNotes(ui, draftText.length),
                    compacting = ui.compacting,
                    webSearch = ui.webSearch,
                    onWebSearch = { on -> if (on && !ui.webNoticeAccepted) showWebNotice = true else vm.setWebSearch(on) },
                    onRemoveImage = { vm.images?.remove(it) },
                    onRemoveAllImages = { vm.images?.clear() },
                    onCancelImport = { vm.images?.cancelImport() },
                    onOpenImage = { openImage(ui.draftImages.names, it) },
                )
            }
        }
    }

    if (viewerImages.isNotEmpty()) {
        CompositionLocalProvider(LocalImageBitmaps provides bitmaps) {
            ImageViewer(viewerImages, viewerStart, onDismiss = { viewerImages = emptyList() })
        }
    }

    // ------------------------------------------------------------------ feuilles du bas

    if (showModels) {
        ModelPickerSheet(
            models = ui.models,
            selectedId = ui.modelId,
            activeProvider = ui.activeProvider,
            providersWithKey = ui.providersWithKey,
            plan = ui.plan,
            filter = ui.modelFilter,
            onFilter = vm::setModelFilter,
            onSelect = { id ->
                vm.setModel(id)
                showModels = false
            },
            onSwitchProvider = vm::setActiveProvider,
            onRefresh = vm::refreshModels,
            onDismiss = { showModels = false },
        )
    }
    if (showPrompts && ui.isDraft) {
        PromptPickerSheet(
            prompts = ui.prompts,
            selectedId = ui.selectedPromptId,
            defaultId = ui.defaultPromptId,
            onSelect = { id ->
                vm.setPrompt(id)
                showPrompts = false
            },
            onManage = {
                showPrompts = false
                onOpenPrompts()
            },
            onDismiss = { showPrompts = false },
        )
    }
    if (showParams) {
        GenParamsSheet(
            params = ui.params,
            onChange = vm::setParams,
            modelId = ui.modelId,
            reasoningEfforts = ui.modelInfo?.reasoningEfforts,
            onDismiss = {
                vm.flushParams()
                showParams = false
            },
        )
    }

    val aside by vm.aside.collectAsStateWithLifecycle()
    val asideActions = remember(vm) {
        AsideActions(
            onAsk = vm::openAside, onRetry = vm::retryAside, onStop = vm::stopAside, onClose = vm::closeAside,
            onCopy = { copyToClipboard(context, it) },
            onInsert = {
                setDraft(insertInDraft(draftText, it))
                vm.closeAside()
            },
        )
    }
    val editsContext = EditsContext(editBatches, ui.thread, vm::undoEdits) { id ->
        showEdits = false
        vm.closeAside()
        following.value = false
        scope.launch {
            listState.scrollToMessage(ui.thread, ui.thread.indexOfFirst { it.message.id == id })
            following.value = !listState.canScrollForward
        }
    }
    aside?.let { state ->
        AsideSheet(state, asideActions, editsContext)
    }
    if (showEdits) EditsSheet(editsContext, onDismiss = { showEdits = false })
    val selection by vm.selection.collectAsStateWithLifecycle()
    selection?.let { request ->
        SelectionDialog(request, onCopyAll = { copyToClipboard(context, it) }, onDismiss = { vm.selection.value = null })
    }
    if (showContext) {
        ContextSheet(
            ui, contextMeter(ui, draftText.length),
            onCompact = { kind ->
                showContext = false
                vm.compact(kind)
            },
            onAutoCompact = vm::setAutoCompact,
            onOpenSummary = {
                showContext = false
                showSummary = true
            },
            onDismiss = { showContext = false },
        )
    }
    val compaction = ui.compaction
    if (showSummary && compaction != null) {
        SummarySheet(
            compaction, ui.generating,
            onSave = { vm.editSummary(compaction.compaction.id, it) },
            onRedo = { kind ->
                showSummary = false
                vm.compact(kind, redo = true)
            },
            onUndo = {
                showSummary = false
                vm.undoCompaction(compaction.compaction.id)
            },
            onDismiss = { showSummary = false },
        )
    }

    // ------------------------------------------------------------------ dialogues

    if (showWebNotice) {
        WebNoticeDialog(
            onAccept = {
                showWebNotice = false
                vm.setWebSearch(true)
            },
            onDismiss = { showWebNotice = false },
        )
    }
    if (showPromptText) {
        SystemPromptDialog(
            name = ui.promptName,
            text = ui.promptText,
            onCopy = { text -> copy(text, "Prompt copié") },
            onDismiss = { showPromptText = false },
        )
    }
    if (showRename && !ui.isDraft) {
        RenameDialog(
            initial = ui.title,
            onConfirm = { title ->
                vm.rename(title)
                showRename = false
            },
            onDismiss = { showRename = false },
        )
    }
    deleteTarget?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Supprimer ce message ?") },
            text = {
                Text(
                    "Ce message ET toute la suite de la conversation qui en dépend " +
                        "(ses réponses et leurs variantes) seront supprimés. Cette action est irréversible.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    vm.deleteMessage(id)
                }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Annuler") } },
        )
    }
}

// ------------------------------------------------------------------------------------------------

/** Remarques sur les images, au-dessus du champ de saisie. */
internal fun imageNotes(ui: ChatUiState, draftChars: Int): List<ComposerNote> = buildList {
    val draft = ui.draftImages.names.size
    val thread = ui.threadImages
    if (ui.vision == false) {
        if (draft > 0) add(ComposerNote(ImageNotices.NO_VISION_DRAFT, warning = true))
        else if (thread > 0) add(ComposerNote(ImageNotices.NO_VISION_CHAT))
        return@buildList
    }
    if (ui.droppedImages > 0) add(ComposerNote(ImageNotices.dropped(ui.droppedImages)))
    if (draft > 0 && ui.draftImages.tooHeavy) {
        add(ComposerNote(ImageNotices.TOO_HEAVY, warning = true))
    } else if (draft > 0) {
        val chars = draftChars + ui.promptText.orEmpty().length + ui.thread.sumOf { it.message.content.length }
        val plan = ui.plan.takeIf { ui.modelInfo?.provider == Provider.FEATHERLESS }
        ImageNotices.context(
            draft + thread - ui.droppedImages, chars, ui.modelInfo?.effectiveContextLength(plan) ?: 0,
        )?.let { add(ComposerNote(it)) }
    }
}

private const val PREF_NOTIFICATION_ASKED = "notification_permission_asked"

private fun copyToClipboard(context: Context, text: String): Boolean = try {
    val manager = context.getSystemService(ClipboardManager::class.java)
    manager.setPrimaryClip(ClipData.newPlainText("FW Chat", text))
    true
} catch (e: Exception) {
    false
}

/** Pastilles [Modèle] et [Prompt système] sous la barre du haut. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatPills(ui: ChatUiState, onModel: () -> Unit, onPrompt: () -> Unit, modifier: Modifier = Modifier) {
    // Pas de pastilles « fausses » (« Choisir un modèle ») avant la fin du chargement: on réserve la hauteur.
    if (!ui.loaded) {
        Spacer(modifier.fillMaxWidth().height(48.dp))
        return
    }
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    val colors = AssistChipDefaults.assistChipColors(containerColor = container)
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val modelLabel = when {
            ui.modelId == null -> "Choisir un modèle"
            !ui.modelAvailable -> "${shortModelName(ui.modelId)} · indisponible"
            else -> shortModelName(ui.modelId)
        }
        val modelProvider = ui.modelId?.let { Provider.fromModelId(it) }
        val foreignProvider = modelProvider?.takeIf { it != ui.activeProvider }
        AssistChip(
            onClick = onModel,
            label = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(modelLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (ui.modelId != null && ui.modelAvailable && modelProvider != Provider.FEATHERLESS) {
                        Spacer(Modifier.width(4.dp))
                        if (ui.modelInfo != null) {
                            CostBadge(ui.modelInfo, fontSize = 10.sp)
                        } else {
                            CostBadge(ui.modelId, fontSize = 10.sp)
                        }
                    }
                    if (foreignProvider != null) {
                        // Modèle d'un autre fournisseur que le mode actif: petite marque discrète.
                        Spacer(Modifier.width(6.dp))
                        Text(
                            foreignProvider.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            },
            leadingIcon = { Icon(Icons.Outlined.Memory, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = { Icon(Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp)) },
            colors = colors,
            border = null,
            modifier = Modifier.weight(1f, fill = false).semantics {
                contentDescription = "Modèle : $modelLabel." +
                    (foreignProvider?.let { " Fournisseur ${it.label}." } ?: "") +
                    ((ui.modelInfo?.let { costDescription(it) } ?: ui.modelId?.let { costDescription(it) })?.let { " $it." } ?: "") +
                    " Appuyer pour changer."
            },
        )
        val promptLabel = ui.promptName ?: if (ui.promptLocked) "Sans prompt système" else "Aucun prompt système"
        AssistChip(
            onClick = onPrompt,
            label = { Text(promptLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = {
                Icon(
                    if (ui.promptLocked) Icons.Filled.Lock else Icons.Outlined.Description,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = if (ui.promptLocked) null else {
                { Icon(Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp)) }
            },
            colors = colors,
            border = null,
            modifier = Modifier.weight(1f, fill = false).semantics {
                contentDescription = if (ui.promptLocked) {
                    "Prompt système : $promptLabel, verrouillé. Appuyer pour le lire."
                } else {
                    "Prompt système : $promptLabel. Appuyer pour changer."
                }
            },
        )
    }
}

@Composable
private fun EmptyState(ui: ChatUiState, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(32.dp),
        )
        Text(
            if (ui.isDraft) "Que puis-je faire pour toi ?" else "Cette conversation est vide.",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        if (ui.isDraft) {
            Text(
                if (ui.models.isEmpty()) {
                    "Aucun modèle chargé : ouvre la pastille du modèle pour recharger la liste."
                } else {
                    "Choisis le modèle et le prompt système ci-dessus avant d'écrire : le prompt sera figé au premier message."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SystemPromptDialog(name: String?, text: String?, onCopy: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (text == null) "Sans prompt système" else name ?: "Prompt système") },
        text = {
            if (text == null) {
                Text("Ce chat a été créé sans prompt système.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Figé à la création du chat : il ne peut plus être modifié.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(
                            text,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
        dismissButton = if (text != null) {
            { TextButton(onClick = { onCopy(text) }) { Text("Copier") } }
        } else null,
    )
}

@Composable
private fun RenameDialog(initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    // Texte initial entièrement sélectionné, focus (donc clavier) dès l'ouverture, « OK » du clavier = Renommer.
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (_: IllegalStateException) {
            // Le champ n'est pas encore attaché: sans importance.
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Renommer le chat") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                placeholder = { Text("Nouveau chat") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (value.text.isNotBlank()) onConfirm(value.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.text) }, enabled = value.text.isNotBlank()) { Text("Renommer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** Bouton discret « ↓ », visible seulement quand on n'est pas en bas. (Fonction à part: évite le conflit d'AnimatedVisibility avec ColumnScope.) */
@Composable
private fun ScrollDownButton(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.padding(end = 16.dp, bottom = 12.dp),
    ) {
        SmallFloatingActionButton(
            onClick = onClick,
            modifier = Modifier.minimumInteractiveComponentSize(),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Aller en bas de la conversation")
        }
    }
}
