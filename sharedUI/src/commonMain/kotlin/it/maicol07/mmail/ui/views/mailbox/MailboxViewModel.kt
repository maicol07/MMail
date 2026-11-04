package it.maicol07.mmail.ui.views.mailbox

import androidx.lifecycle.viewModelScope
import it.maicol07.mmail.core.StateViewModel
import it.maicol07.mmail.data.*
import kotlinx.coroutines.launch

data class MailboxUiState(
    val mailbox: MailboxState = MailboxState(),
    val account: String? = null,
    val accountId: String? = null,
    val accounts: List<MailAccount> = emptyList(),
    val busy: Boolean = false,
    val failure: MailFailure? = null,
)

class MailboxViewModel(val provider: MailProvider) : StateViewModel<MailboxUiState>(MailboxUiState()) {
    private val mailboxes = mutableMapOf<String, MailboxState>()
    var mailbox: MailboxState
        get() = state.mailbox
        set(value) { update { copy(mailbox = value) } }

    init {
        perform {
            val address = provider.restoreAccount()
            activate(address)
            if (address != null) refresh()
        }
    }

    fun perform(operation: suspend () -> Unit) {
        if (state.busy) return
        update { copy(busy = true, failure = null) }
        viewModelScope.launch {
            try {
                operation()
            } catch (exception: MailProviderException) {
                update { copy(failure = exception.failure) }
            } finally {
                update { copy(busy = false) }
            }
        }
    }

    private fun activate(address: String?) {
        state.accountId?.let { mailboxes[it] = mailbox }
        val managed = provider as? AccountMailProvider
        val id = managed?.activeAccount?.id ?: address
        update { copy(account = address, accountId = id, accounts = managed?.accounts.orEmpty(), mailbox = mailboxes[id] ?: MailboxState()) }
    }

    suspend fun signIn() {
        activate(provider.signIn())
        refresh()
    }

    suspend fun signIn(kind: ProviderKind, credentials: EasCredentials?) {
        val managed = provider as? AccountMailProvider ?: throw MailProviderException(MailFailure.Authentication)
        activate(managed.signIn(kind, credentials))
        refresh()
    }

    suspend fun selectAccount(id: String) {
        val managed = provider as? AccountMailProvider ?: return
        managed.selectAccount(id)
        activate(managed.activeAccount?.address)
        if (mailbox.loadedFolders.isEmpty()) refresh()
    }

    suspend fun signOut() {
        val removed = state.accountId
        provider.signOut()
        activate((provider as? AccountMailProvider)?.activeAccount?.address)
        mailboxes.remove(removed)
        if (state.account != null && mailbox.loadedFolders.isEmpty()) refresh()
    }

    suspend fun refresh(folder: Folder = Folder.Inbox) {
        // Publish summaries before enumerating folders; mailbox navigation remains available.
        mailbox = provider.loadMailbox().copy(folders = mailbox.folders)
        mailbox = mailbox.copy(folders = provider.loadFolders())
        if (folder != Folder.Starred && folder in mailbox.folders.map { it.folder }) mailbox = provider.loadFolder(mailbox, folder)
    }

    suspend fun openMessage(mail: Mail): Mail {
        val full = provider.loadMessage(mail)
        mailbox = mailbox.copy(messages = mailbox.messages.map { if (it.id == full.id) full else it })
        return full
    }

    suspend fun toggleStar(id: String) {
        val mail = mailbox.messages.find { it.id == id } ?: return
        provider.setStarred(id, !mail.starred)
        mailbox = mailbox.toggleStar(id)
    }

    suspend fun markRead(id: String) {
        provider.markRead(id)
        mailbox = mailbox.markRead(id)
    }

    suspend fun move(id: String, destination: Folder) {
        provider.move(id, destination)
        mailbox = mailbox.move(id, destination)
    }

    suspend fun loadFolder(folder: Folder) { mailbox = provider.loadFolder(mailbox, folder) }
    suspend fun loadMore(folder: Folder) { mailbox = provider.loadMore(mailbox, folder) }
    suspend fun send(recipient: String, subject: String, body: String, replyTo: String?) = provider.send(recipient, subject, body, replyTo)
    fun openAttachments(mail: Mail) = provider.openAttachments(mail)
}
