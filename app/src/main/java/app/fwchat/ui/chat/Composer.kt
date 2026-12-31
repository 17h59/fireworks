package app.fwchat.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.fwchat.domain.AsideText
import app.fwchat.domain.CompactionProgress
import kotlinx.coroutines.delay

/**
 * Zone de saisie en bas. Entrée = nouvelle ligne. Le bouton devient « Stop » pendant la génération.
 *
 * Insets: `imePadding()` PUIS `navigationBarsPadding()` (dans cet ordre: la hauteur du clavier consomme celle de la
 * barre de navigation, pas de double marge). Le composer ne passe donc jamais sous la barre de navigation ni le clavier.
 */
@Composable
internal fun Composer(
    text: String,
    onTextChange: (String) -> Unit,
    generating: Boolean,
    sendEnabled: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    images: DraftImagesState = DraftImagesState(),
    /** null = le modèle ne lit pas les images: pas de bouton. */
    imageActions: ImageActions? = null,
    /** Remarques discrètes au-dessus du champ. */
    notes: List<ComposerNote> = emptyList(),
    onRemoveImage: (String) -> Unit = {},
    onRemoveAllImages: () -> Unit = {},
    onCancelImport: () -> Unit = {},
    onOpenImage: (Int) -> Unit = {},
    compacting: CompactionProgress? = null,
    webSearch: Boolean = false,
    /** null = pas de bouton. */
    onWebSearch: ((Boolean) -> Unit)? = null,
) {
    // Une question à part peut partir pendant que l'IA répond.
    val aside = AsideText.question(text) != null
    // Un texte venu d'ailleurs (suggestion, insertion) place le curseur à la fin.
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    var focused by remember { mutableStateOf(false) }
    ReleaseFocusWithKeyboard(focused)
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            // Insets DANS la surface: son fond couvre aussi la zone sous la barre de navigation.
            Modifier
                .imePadding()
                .navigationBarsPadding()
                // Paysage: encoche / barres latérales restantes (déjà consommées par navigationBarsPadding exclues).
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (note in notes) NoteLine(note)
            compacting?.let { CompactingLine(it) }
            images.importing?.let { ImportLine(it, onCancelImport) }
            if (images.names.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            images.checking -> "Préparation des images…"
                            images.names.size == 1 -> "1 image"
                            else -> "${images.names.size} images"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    if (images.names.size > 1) TextButton(onClick = onRemoveAllImages) { Text("Tout retirer") }
                }
                RemovableImages(images.names, onRemoveImage, onOpenImage)
            }
            if (AsideText.suggests(text)) {
                SuggestionChip(onClick = { onTextChange("/btw ") }, label = { Text("/btw · question à part") })
            }
            // Pas d'espacement automatique: celui des boutons doit disparaître avec eux.
            Row(verticalAlignment = Alignment.Bottom) {
                if (imageActions != null || onWebSearch != null) {
                    AnimatedVisibility(
                        visible = !focused,
                        enter = expandHorizontally(tween(BUTTONS_MS)) + fadeIn(tween(BUTTONS_MS)),
                        exit = shrinkHorizontally(tween(BUTTONS_MS)) + fadeOut(tween(BUTTONS_MS)),
                    ) {
                        Row(Modifier.padding(end = 8.dp)) {
                            if (imageActions != null) ImageButton(imageActions, enabled = images.importing == null)
                            if (onWebSearch != null) WebButton(webSearch, onWebSearch)
                        }
                    }
                }
                TextField(
                    value = field,
                    onValueChange = {
                        field = it
                        if (it.text != text) onTextChange(it.text)
                    },
                    modifier = Modifier.weight(1f).padding(end = 8.dp).onFocusChanged { focused = it.isFocused },
                    // Le globe est caché pendant la saisie: le champ vide rappelle que le web est activé.
                    placeholder = { Text(if (focused && webSearch) "Message… (web activé)" else "Message…", maxLines = 1) },
                    minLines = 1,
                    maxLines = 6,
                    shape = RoundedCornerShape(26.dp),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Default,
                    ),
                    colors = composerFieldColors(),
                )
                if (generating && !aside) {
                    FilledIconButton(onClick = onStop, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Filled.Stop, contentDescription = "Arrêter la génération")
                    }
                } else {
                    FilledIconButton(onClick = onSend, enabled = sendEnabled, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Envoyer")
                    }
                }
            }
        }
    }
}

/** Durée de l'effacement des boutons quand on se met à écrire. */
private const val BUTTONS_MS = 150

/** Clavier fermé (retour, flèche du bas): le champ rend le focus, donc les boutons reviennent. Le texte reste. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReleaseFocusWithKeyboard(focused: Boolean) {
    val keyboard = WindowInsets.isImeVisible
    val focusManager = LocalFocusManager.current
    // Focus d'abord, clavier ensuite: rien à rendre tant que le clavier n'a pas été vu (clavier physique compris).
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(focused, keyboard) {
        if (!focused) {
            seen = false
        } else if (keyboard) {
            seen = true
        } else if (seen) {
            delay(100) // changer de clavier le cache un instant
            focusManager.clearFocus()
        }
    }
}

@Composable
internal fun composerFieldColors() = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
    )

/** Ouvre la galerie ou les fichiers. */
@Immutable
internal class ImageActions(val onPhotos: () -> Unit, val onFiles: () -> Unit)

@Immutable
internal data class ComposerNote(val text: String, val warning: Boolean = false)

@Composable
private fun NoteLine(note: ComposerNote) {
    Text(
        note.text,
        style = MaterialTheme.typography.bodySmall,
        color = if (note.warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
}

@Composable
private fun ImportLine(progress: ImportProgress, onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Ajout ${progress.done}/${progress.total}", style = MaterialTheme.typography.labelLarge)
        LinearProgressIndicator(
            progress = { progress.done.toFloat() / progress.total.coerceAtLeast(1) },
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onCancel) { Text("Annuler") }
    }
}

@Composable
private fun WebButton(on: Boolean, onChange: (Boolean) -> Unit) {
    FilledIconToggleButton(
        checked = on,
        onCheckedChange = onChange,
        modifier = Modifier.padding(vertical = 2.dp).size(48.dp).padding(4.dp),
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Transparent,
            contentColor = LocalContentColor.current,
            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) { Icon(Icons.Outlined.Language, contentDescription = "Recherche web") }
}

@Composable
private fun ImageButton(actions: ImageActions, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.padding(vertical = 2.dp).size(48.dp)) {
            Icon(Icons.Outlined.Image, contentDescription = "Ajouter des images")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Photos") },
                leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                onClick = {
                    open = false
                    actions.onPhotos()
                },
            )
            DropdownMenuItem(
                text = { Text("Fichiers") },
                leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                onClick = {
                    open = false
                    actions.onFiles()
                },
            )
        }
    }
}
