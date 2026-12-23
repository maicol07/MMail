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
    /** Finds people matching [query] in the account's server contacts; empty when it has none or did not allow reading them. */
    suspend fun searchContacts(query: String): List<Contact> = emptyList()
    suspend fun loadMessage(mail: Mail): Mail
    suspend fun setRead(id: String, read: Boolean)
    suspend fun setStarred(id: String, starred: Boolean)
    suspend fun move(id: String, destination: Folder)
    suspend fun send(draft: Draft)
    val forwardedContent: ForwardedContent get() = ForwardedContent.InDraft
    /** Whether drafts can be saved on the server; otherwise they stay in memory. */
    val savesDrafts: Boolean get() = false
    /** Creates a server draft when [id] is null, otherwise replaces draft [id]; returns the draft ID. Never retried. */
    suspend fun saveDraft(id: String?, draft: Draft): String = throw MailProviderException(MailFailure.Rejected)
    /** The server draft ID of a message listed in Drafts. */
    suspend fun draftId(mail: Mail): String = throw MailProviderException(MailFailure.Rejected)
    /** Saves [draft] into draft [id] and sends it, which removes it from Drafts. Never retried. */
    suspend fun sendDraft(id: String, draft: Draft): Unit = throw MailProviderException(MailFailure.Rejected)
    /**
     * Uploads [attachments] and sends them with [draft]; [draftId] is its server draft when [savesDrafts]. Never retried.
     * Calling it again after a failure does not attach the same file twice.
     */
    suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>): Unit =
        throw MailProviderException(MailFailure.Rejected)
    /** Deletes draft [id] from the server. Never retried. */
    suspend fun deleteDraft(id: String): Unit = throw MailProviderException(MailFailure.Rejected)
    suspend fun loadAttachments(mail: Mail): List<MailAttachment>
    /** Open, save and share download first, reporting the bytes received so far from any thread. */
    suspend fun openAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit)
    suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String, onProgress: (Long) -> Unit)
    suspend fun shareAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit)
    /** Downloads [attachment] to the private cache, which may later prune it, and returns the file's path. */
    suspend fun cacheAttachment(mail: Mail, attachment: MailAttachment): String = throw MailProviderException(MailFailure.Rejected)
}

data class MailAttachment(
    val id: String, val name: String, val contentType: String, val downloadable: Boolean = true, val size: Long? = null,
    /** What `cid:` URLs in the HTML body refer to; never persisted. */
    val contentId: String? = null,
    /** A link to a cloud file, which opens in the browser instead of downloading; never persisted. */
    val cloudLink: Boolean = false,
) {
    init { require(size == null || size >= 0) }
}

/** A Content-ID without the angle brackets some servers keep. */
internal fun contentId(value: String?): String? = value?.trim()?.removeSurrounding("<", ">")?.ifBlank { null }

/** An image of the message itself, downloaded to the private file at [path]. */
data class InlineImage(val path: String, val contentType: String)

/** A local document picked in the composer, read only when sending; a null [size] is unknown. */
data class OutgoingAttachment(val uri: String, val name: String, val contentType: String, val size: Long?)

/** Composer content; recipients are separated by commas. Outlook does not save a list with an incomplete address yet. */
data class Draft(
    val recipient: String = "", val subject: String = "", val body: String = "",
    val source: DraftSource? = null,
    val cc: String = "", val bcc: String = "",
    /** Formatted content, with [body] as its plain-text alternative; null when composing plain text. */
    val htmlBody: String? = null,
) {
    val isBlank: Boolean get() = listOf(recipient, cc, bcc, subject, body).all { it.isBlank() }
    /** A forward may have no text of its own. */
    val isSendable: Boolean get() = areValidRecipients(recipient) && listOf(cc, bcc).all { it.isBlank() || areValidRecipients(it) } &&
        subject.isNotBlank() && (body.isNotBlank() || source?.kind == DraftKind.Forward)
}

enum class DraftKind { Reply, ReplyAll, Forward }

/** The message being answered or forwarded. */
data class DraftSource(val id: String, val kind: DraftKind)

/** The content of a message listed in Drafts, whose source is only known to the server. */
fun Mail.toDraft(): Draft = Draft(recipient, subject, body, cc = cc, bcc = bcc, htmlBody = htmlBody)

/** Who adds the original attachments to a forward: the server draft, the client while sending, or the server along with the original text. */
enum class ForwardedContent { InDraft, OnSend, ByServer }

enum class ProviderKind { Outlook, Google, ExchangeActiveSync, Imap }

data class MailAccount(val id: String, val address: String, val provider: ProviderKind)

/** A message addressed by its provider-qualified account ID, e.g. from a notification. */
data class MessageTarget(val accountId: String, val messageId: String)

/** What the user types for providers without an interactive sign-in of their own. */
sealed interface AccountCredentials

class EasCredentials(val server: String, val username: String, val password: String, val address: String) : AccountCredentials

/** Both encrypt the connection before signing in; plaintext is never an option. */
enum class MailSecurity { Tls, StartTls }

data class MailServer(val host: String, val port: Int, val security: MailSecurity) {
    val isValid: Boolean get() = host.isNotBlank() && host.none { it.isWhitespace() || it in "/:@" } && port in 1..65535
}

class ImapCredentials(val address: String, val username: String, val password: String, val imap: MailServer, val smtp: MailServer) : AccountCredentials {
    val isValid: Boolean get() = isValidRecipient(address) && username.isNotBlank() && password.isNotEmpty() && imap.isValid && smtp.isValid
}

sealed interface EasDiscovery {
    data class Found(val server: String) : EasDiscovery
    /** Another [host] answers for the account; it must not receive the credentials until the user confirms. */
    data class Redirect(val url: String, val host: String, val address: String) : EasDiscovery
}

/** Account discovery and authentication belong to the provider, never to the mailbox UI. */
interface AccountMailProvider : MailProvider {
    val kind: ProviderKind
    val accounts: List<MailAccount>
    val activeAccount: MailAccount?
    suspend fun selectAccount(id: String)
    /** Selects [id] for the next operations without remembering it as the user's choice. */
    suspend fun useAccount(id: String) = selectAccount(id)
    /** Whether the user last chose to see every account together. */
    val allAccountsSelected: Boolean get() = false
    /** Remembers that the user wants to see every account together; the selected account stays the same. */
    fun selectAllAccounts() {}
    /** The provider of account [id], for what does not depend on the selection, such as [savesDrafts]. */
    fun providerOf(id: String): MailProvider = this
    suspend fun photo(address: String?): ByteArray?
    /** Like [photo] for account [accountId], whatever the selection; pictures load while other operations change it. */
    suspend fun photoOf(accountId: String, address: String?): ByteArray? = photo(address)
    suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?): String {
        if (kind != this.kind || credentials != null) throw MailProviderException(MailFailure.Authentication)
        return signIn()
    }
    /** Looks up the server of [credentials], whose own server is ignored; [confirmed] continues from a redirect the user accepted. */
    suspend fun discoverServer(credentials: EasCredentials, confirmed: EasDiscovery.Redirect?): EasDiscovery =
        throw MailProviderException(MailFailure.ServerNotFound)
}

class ProviderRegistry(val providers: List<AccountMailProvider>) {
    init { require(providers.map { it.kind }.distinct().size == providers.size) }
    fun provider(kind: ProviderKind): AccountMailProvider? = providers.find { it.kind == kind }
}

/** [NotDownloaded] means that a message never opened before was read without a connection. */
enum class MailFailure { Authentication, Network, NotDownloaded, Throttled, Rejected, InvalidResponse, SendUncertain, DevicePolicy, GoogleConfiguration, NoAttachmentApp, AttachmentTooLarge, AttachmentUnreadable, ServerNotFound, InsecureConnection }

class MailProviderException(val failure: MailFailure, cause: Throwable? = null) : Exception(failure.name, cause)
