package it.maicol07.mmail.data

interface MailProvider {
    val configured: Boolean
    suspend fun restoreAccount(): String?
    suspend fun signIn(): String
    suspend fun signOut()
    suspend fun loadMailbox(): MailboxState
    suspend fun loadFolders(): List<AccountFolder> = emptyList()
    suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState = loadMore(mailbox, folder)
    suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState
    suspend fun loadMessage(mail: Mail): Mail
    suspend fun markRead(id: String)
    suspend fun setStarred(id: String, starred: Boolean)
    suspend fun move(id: String, destination: Folder)
    suspend fun send(recipient: String, subject: String, body: String, replyTo: String?)
    fun openAttachments(mail: Mail)
}

enum class ProviderKind { Outlook, Google, ImapSmtp, ExchangeActiveSync }

data class MailAccount(val id: String, val address: String, val provider: ProviderKind)

/** Account discovery and authentication belong to the provider, never to the mailbox UI. */
interface AccountMailProvider : MailProvider {
    val kind: ProviderKind
    val accounts: List<MailAccount>
    val activeAccount: MailAccount?
    suspend fun selectAccount(id: String)
    suspend fun photo(address: String?): ByteArray?
}

class ProviderRegistry(val providers: List<AccountMailProvider>) {
    init { require(providers.map { it.kind }.distinct().size == providers.size) }
    fun provider(kind: ProviderKind): AccountMailProvider? = providers.find { it.kind == kind }
}

enum class MailFailure { Authentication, Network, Throttled, Rejected, InvalidResponse, SendUncertain }

class MailProviderException(val failure: MailFailure, cause: Throwable? = null) : Exception(failure.name, cause)
