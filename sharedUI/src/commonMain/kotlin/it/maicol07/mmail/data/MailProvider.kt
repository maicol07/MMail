package it.maicol07.mmail.data

interface MailProvider {
    val configured: Boolean
    suspend fun restoreAccount(): String?
    suspend fun signIn(): String
    suspend fun signOut()
    suspend fun loadMailbox(): MailboxState
    /**
     * Applies server changes since [mailbox]'s sync cursors to its loaded folders; an empty mailbox loads from scratch.
     * Expired cursors resynchronize only the affected folder or mailbox.
     */
    suspend fun sync(mailbox: MailboxState): MailboxState
    suspend fun loadFolders(): List<AccountFolder> = emptyList()
    suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState = loadMore(mailbox, folder)
    suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState
    /** Searches [folder] on the server; a null [cursor] starts a new search, otherwise continues [MailboxState.search]. */
    suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState
    suspend fun loadMessage(mail: Mail): Mail
    suspend fun markRead(id: String)
    suspend fun setStarred(id: String, starred: Boolean)
    suspend fun move(id: String, destination: Folder)
    suspend fun send(recipient: String, subject: String, body: String, replyTo: String?)
    suspend fun loadAttachments(mail: Mail): List<MailAttachment>
    suspend fun openAttachment(mail: Mail, attachment: MailAttachment)
    suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String)
    suspend fun shareAttachment(mail: Mail, attachment: MailAttachment)
}

data class MailAttachment(val id: String, val name: String, val contentType: String, val downloadable: Boolean = true, val size: Long? = null) {
    init { require(size == null || size >= 0) }
}

enum class ProviderKind { Outlook, Google, ExchangeActiveSync }

data class MailAccount(val id: String, val address: String, val provider: ProviderKind)

/** A message addressed by its provider-qualified account ID, e.g. from a notification. */
data class MessageTarget(val accountId: String, val messageId: String)

class EasCredentials(val server: String, val username: String, val password: String, val address: String)

/** Account discovery and authentication belong to the provider, never to the mailbox UI. */
interface AccountMailProvider : MailProvider {
    val kind: ProviderKind
    val accounts: List<MailAccount>
    val activeAccount: MailAccount?
    suspend fun selectAccount(id: String)
    suspend fun photo(address: String?): ByteArray?
    suspend fun signIn(kind: ProviderKind, credentials: EasCredentials?): String {
        if (kind != this.kind || credentials != null) throw MailProviderException(MailFailure.Authentication)
        return signIn()
    }
}

class ProviderRegistry(val providers: List<AccountMailProvider>) {
    init { require(providers.map { it.kind }.distinct().size == providers.size) }
    fun provider(kind: ProviderKind): AccountMailProvider? = providers.find { it.kind == kind }
}

enum class MailFailure { Authentication, Network, Throttled, Rejected, InvalidResponse, SendUncertain, DevicePolicy, GoogleConfiguration, NoAttachmentApp }

class MailProviderException(val failure: MailFailure, cause: Throwable? = null) : Exception(failure.name, cause)
