package app.fwchat.data.net

import app.fwchat.domain.AccountRepository
import app.fwchat.domain.AccountState
import app.fwchat.domain.ChatApi
import app.fwchat.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Solde et abonnement du compte NanoGPT, en mémoire seulement (rien n'est écrit sur le disque). */
class AccountRepositoryImpl(
    private val api: ChatApi,
    private val settings: SettingsRepository,
) : AccountRepository {
    private val _state = MutableStateFlow(AccountState())
    override val state: StateFlow<AccountState> = _state.asStateFlow()
    private val lock = Mutex()
    private var lastKey: String? = null

    override suspend fun refresh() = lock.withLock {
        try {
            val key = settings.apiKey(api.provider)
            if (key != lastKey) {
                // Autre clé, donc autre compte: ne jamais afficher les chiffres du précédent.
                lastKey = key
                _state.value = AccountState()
            }
            if (key.isNullOrBlank()) return@withLock
            _state.update { it.copy(loading = true) }
            val account = api.account(key)
            _state.value = AccountState(account = account)
        } catch (e: CancellationException) {
            _state.update { it.copy(loading = false) }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e) }
        }
    }
}
