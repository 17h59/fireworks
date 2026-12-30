package app.fwchat.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.fwchat.domain.Message
import app.fwchat.domain.MessageStatus
import app.fwchat.domain.Role
import app.fwchat.domain.StreamingText
import app.fwchat.domain.ThreadItem
import app.fwchat.ui.theme.FwChatTheme

/** Appels recus par l'ecran de test. */
class Calls {
    val list = mutableListOf<String>()
}

fun callbacks(calls: Calls = Calls()) = MessageCallbacks(
    onCopy = { calls.list += "copy:$it" }, onStartEdit = {}, onCancelEdit = {}, onSaveEdit = { _, _, _ -> }, onSendEdit = { _, _, _ -> },
    onRegenerate = {}, onRetry = {}, onFork = {}, onDelete = {}, onSibling = { _, _ -> }, onThinkingToggle = { _, _ -> },
    onThinkingShowAll = { _, _ -> }, onThinkingShrink = { _, _ -> }, onOpenCompaction = { calls.list += "summary" },
)

fun uiMessage(id: String, role: Role, text: String, status: MessageStatus = MessageStatus.COMPLETE) = Message(
    id, "c", null, role, text, null, null, 1, 1, if (role == Role.ASSISTANT) "accounts/fireworks/models/glm-5p3" else null,
    status, null, null, false, if (role == Role.ASSISTANT) 12_431 else null, if (role == Role.ASSISTANT) 640 else null, null,
)

fun uiThread(vararg messages: Message) = messages.map { ThreadItem(it, listOf(it.id)) }

/** Fil + compteur + champ de saisie, comme a l'ecran. */
@Composable
internal fun ChatFixture(
    ui: ChatUiState, dark: Boolean, cb: MessageCallbacks = callbacks(),
    streaming: State<Map<String, StreamingText>> = remember { mutableStateOf(emptyMap()) },
    draft: String = "", composer: @Composable () -> Unit = {
        Composer(
            draft, {}, ui.generating, draft.isNotBlank(), {}, {}, notes = compactionNotes(ui), compacting = ui.compacting,
        )
    },
) {
    FwChatTheme(darkTheme = dark) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                contextMeter(ui, draft.length)?.let { ContextMeterBar(it, {}) }
                Box(Modifier.weight(1f)) {
                    MessageList(ui, streaming, cb, rememberLazyListState(), remember { mutableStateOf(false) })
                }
                composer()
            }
        }
    }
}
