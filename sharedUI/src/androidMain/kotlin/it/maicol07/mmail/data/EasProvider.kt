package it.maicol07.mmail.data

import android.content.Context
import java.util.UUID
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class EasProvider(context: Context) : NativeAttachmentProvider(context) {
    private val store = EasAccountStore(context.applicationContext)
    private var stored: List<EasStoredAccount> = emptyList()
    private val clients = mutableMapOf<String, EasClient>()
    private var selected: String? = null
    private var restored = false
    override val kind = ProviderKind.ExchangeActiveSync
    override val configured = true
    override val accounts: List<MailAccount> get() = stored.map { MailAccount(it.id, it.credentials.address, kind) }
    override val activeAccount: MailAccount? get() = accounts.find { it.id == selected }
    private val current: EasClient get() {
        val account = stored.find { it.id == selected } ?: throw MailProviderException(MailFailure.Authentication)
        return clients.getOrPut(account.id) { EasClient(account.credentials, account.deviceId) }
    }
    override suspend fun restoreAccount(): String? {
        stored = withContext(Dispatchers.IO) { store.read() }
        restored = true
        selected = stored.firstOrNull()?.id
        return activeAccount?.address
    }
    override suspend fun signIn(): String = throw MailProviderException(MailFailure.Authentication)
    override suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?): String {
        if (kind != this.kind || credentials !is EasCredentials || credentials.username.isBlank() || ':' in credentials.username || credentials.password.isEmpty() || !isValidRecipient(credentials.address)) {
            throw MailProviderException(MailFailure.Authentication)
        }
        if (!restored) restoreAccount()
        val connection = EasCredentials(easEndpoint(credentials.server).toString(), credentials.username, credentials.password, credentials.address)
        val previous = stored.find { it.credentials.server == connection.server && it.credentials.username == connection.username }
        val account = EasStoredAccount(previous?.id ?: UUID.randomUUID().toString(), previous?.deviceId ?: UUID.randomUUID().toString().replace("-", ""), connection)
        val client = EasClient(connection, account.deviceId)
        client.loadFolders()
        val updated = stored.filterNot { it.id == account.id } + account
        withContext(Dispatchers.IO) { store.write(updated) }
        stored = updated
        clients[account.id] = client
        selected = account.id
        return credentials.address
    }
    override suspend fun discoverServer(credentials: EasCredentials, confirmed: EasDiscovery.Redirect?): EasDiscovery =
        EasAutodiscover().discover(credentials, confirmed)
    override suspend fun selectAccount(id: String) {
        if (stored.none { it.id == id }) throw MailProviderException(MailFailure.Authentication)
        selected = id
    }
    override suspend fun signOut() {
        clearAttachments()
        val remaining = stored.filterNot { it.id == selected }
        withContext(Dispatchers.IO) { store.write(remaining) }
        clients.remove(selected)
        stored = remaining
        selected = remaining.firstOrNull()?.id
    }
    override suspend fun photo(address: String?): ByteArray? = null
    override suspend fun loadMailbox(): MailboxState = current.loadMailbox()
    override suspend fun sync(mailbox: MailboxState): MailboxState = current.sync(mailbox)
    override suspend fun loadFolders(): List<AccountFolder> = current.loadFolders()
    override suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState = current.loadFolder(mailbox, folder)
    override suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState = current.loadMore(mailbox, folder)
    override suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState =
        current.search(mailbox, folder, query, cursor)
    override suspend fun searchContacts(query: String): List<Contact> = current.searchContacts(query)
    override suspend fun loadMessage(mail: Mail): Mail = current.loadMessage(mail)
    override suspend fun setRead(id: String, read: Boolean) = current.setRead(id, read)
    override suspend fun setStarred(id: String, starred: Boolean) = current.setStarred(id, starred)
    override suspend fun move(id: String, destination: Folder) = current.move(id, destination)
    override suspend fun send(draft: Draft) = current.send(draft)
    override val forwardedContent = ForwardedContent.ByServer
    /** The server does not advertise its limit; only the WBXML length encoding bounds the message here. */
    override suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>) =
        staged(attachments, Int.MAX_VALUE.toLong()) { current.send(draft, it) }
    suspend fun pingInbox(heartbeatSeconds: Int = 480): EasPingResult = current.pingInbox(heartbeatSeconds)

    override suspend fun listAttachments(mail: Mail): List<MailAttachment> = current.loadAttachments(mail)
    override suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File) =
        current.downloadAttachment(attachment, destination)
}
