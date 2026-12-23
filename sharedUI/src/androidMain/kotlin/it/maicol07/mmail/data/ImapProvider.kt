package it.maicol07.mmail.data

import android.content.Context
import android.util.Log
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ImapProvider(context: Context) : NativeAttachmentProvider(context) {
    private val store = ImapAccountStore(context.applicationContext)
    private var stored: List<ImapStoredAccount> = emptyList()
    private val clients = mutableMapOf<String, ImapClient>()
    private var selected: String? = null
    private var restored = false
    override val kind = ProviderKind.Imap
    override val configured = true
    override val accounts: List<MailAccount> get() = stored.map { MailAccount(it.id, it.credentials.address, kind) }
    override val activeAccount: MailAccount? get() = accounts.find { it.id == selected }
    private val current: ImapClient get() {
        val account = stored.find { it.id == selected } ?: throw MailProviderException(MailFailure.Authentication)
        return clients.getOrPut(account.id) { ImapClient(account.credentials) }
    }
    override suspend fun restoreAccount(): String? {
        stored = withContext(Dispatchers.IO) { store.read() }
        restored = true
        selected = stored.firstOrNull()?.id
        return activeAccount?.address
    }
    override suspend fun signIn(): String = throw MailProviderException(MailFailure.Authentication)
    override suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?): String {
        if (kind != this.kind || credentials !is ImapCredentials || !credentials.isValid) throw MailProviderException(MailFailure.Authentication)
        if (!restored) restoreAccount()
        val client = ImapClient(credentials)
        client.loadFolders()
        client.verifySending()
        val previous = stored.find { it.credentials.imap.host.equals(credentials.imap.host, true) && it.credentials.username == credentials.username }
        val account = ImapStoredAccount(previous?.id ?: UUID.randomUUID().toString(), credentials)
        val updated = stored.filterNot { it.id == account.id } + account
        withContext(Dispatchers.IO) { store.write(updated) }
        stored = updated
        clients.put(account.id, client)?.close()
        selected = account.id
        return credentials.address
    }
    override suspend fun selectAccount(id: String) {
        if (stored.none { it.id == id }) throw MailProviderException(MailFailure.Authentication)
        selected = id
    }
    override suspend fun signOut() {
        clearAttachments()
        val remaining = stored.filterNot { it.id == selected }
        withContext(Dispatchers.IO) { store.write(remaining) }
        clients.remove(selected)?.close()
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
    override suspend fun loadMessage(mail: Mail): Mail = current.loadMessage(mail)
    override suspend fun setRead(id: String, read: Boolean) = current.setRead(id, read)
    override suspend fun setStarred(id: String, starred: Boolean) = current.setStarred(id, starred)
    override suspend fun move(id: String, destination: Folder) { current.move(id, destination) }
    override val forwardedContent = ForwardedContent.OnSend
    override val savesDrafts = true
    override suspend fun saveDraft(id: String?, draft: Draft): String = current.saveDraft(id, draft)
    /** Drafts are ordinary messages, addressed by their own ID. */
    override suspend fun draftId(mail: Mail): String = mail.id
    override suspend fun deleteDraft(id: String) = current.deleteDraft(id)
    override suspend fun send(draft: Draft) = sendWithAttachments(null, draft, emptyList())
    override suspend fun sendDraft(id: String, draft: Draft) = sendWithAttachments(id, draft, emptyList())
    /** The server's size limit is checked against the encoded message once connected. */
    override suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>) =
        staged(attachments, Long.MAX_VALUE) { files ->
            if (!current.send(draftId, draft, files)) Log.w("MMail", "operation=imapFileSent state=failed")
        }

    /** See [ImapClient.watchInbox]. */
    suspend fun watchInbox(onChange: suspend () -> Unit): Boolean = current.watchInbox(onChange)

    override suspend fun listAttachments(mail: Mail): List<MailAttachment> = current.loadAttachments(mail)
    override suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File) =
        current.downloadAttachment(mail, attachment, destination)
}
