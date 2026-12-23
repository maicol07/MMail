package it.maicol07.mmail.ui.views.mailbox

import androidx.lifecycle.viewModelScope
import it.maicol07.mmail.core.StateViewModel
import it.maicol07.mmail.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class MailboxUiState(
    val mailbox: MailboxState = MailboxState(),
    val account: String? = null,
    val accountId: String? = null,
    val accounts: List<MailAccount> = emptyList(),
    val restored: Boolean = false,
    val busy: Boolean = false,
    val failure: MailFailure? = null,
    val attachments: Pair<Mail, List<MailAttachment>>? = null,
    val download: AttachmentDownload? = null,
    val draftStatus: DraftStatus? = null,
    /** The active account's server draft being edited. */
    val draftId: String? = null,
    /** Set until the composer of that account is cleared, even by a screen recreated while the message was being sent. */
    val endedComposition: EndedComposition? = null,
)

data class EndedComposition(val accountId: String?, val end: CompositionEnd)

enum class CompositionEnd { Sent, Discarded }

/** The attachment being downloaded; attachment IDs are only unique within their message. */
data class AttachmentDownload(val mailId: String, val attachmentId: String, val bytes: Long) {
    fun bytesFor(mail: Mail, attachment: MailAttachment): Long? = bytes.takeIf { mail.id == mailId && attachment.id == attachmentId }
}

enum class DraftStatus { Saving, Saved, Failed }

/** A server draft and the content it last received, unknown after the process was recreated. */
private data class ServerDraft(val id: String, val saved: Draft?)

class MailboxViewModel(val provider: MailProvider, private val cache: MailboxCache) : StateViewModel<MailboxUiState>(MailboxUiState()) {
    private var pendingSave: Triple<String?, Mail, MailAttachment>? = null
    /** Mailboxes already shown in this session; accounts absent here are refreshed when selected. */
    private val mailboxes = mutableMapOf<String, MailboxState>()
    /** Attachments of the last message that asked for inline images, by account and message ID. */
    private var inlineFiles: Pair<Pair<String?, String>, List<MailAttachment>>? = null
    private var persisted: Pair<String, MailboxState>? = null
    private val operations = Mutex()
    /** The server draft being edited, per account. */
    private val drafts = mutableMapOf<String, ServerDraft>()
    /** Changes when a composition starts or is sent, so autosaves queued earlier are skipped. */
    private var draftGeneration = 0
    // Only touched from the main dispatcher used by viewModelScope.
    private var pending = 0
    var mailbox: MailboxState
        get() = state.mailbox
        set(value) { update { copy(mailbox = value) } }

    init {
        perform {
            val address = try {
                provider.restoreAccount().also { activate(it) }
            } finally {
                update { copy(restored = true) }
            }
            if (address != null) refresh()
            (provider as? CombinedMailProvider)?.restoreFailure?.let { throw it }
        }
    }

    /** Queues [operation] behind earlier ones so user actions are never dropped while the mailbox loads. */
    fun perform(operation: suspend () -> Unit) {
        pending++
        update { copy(busy = true, failure = null) }
        viewModelScope.launch {
            try {
                operations.withLock {
                    try { operation() } finally { persist() }
                }
            } catch (exception: MailProviderException) {
                update { copy(failure = exception.failure) }
            } finally {
                pending--
                update { copy(busy = pending > 0) }
            }
        }
    }

    /** Runs [operation] only when nothing is queued; repeated taps must never send or authorize twice. */
    fun performExclusive(operation: suspend () -> Unit) {
        if (pending == 0) perform(operation)
    }

    /** Saves the active mailbox after every operation, including partially completed ones. */
    private suspend fun persist() {
        val id = state.accountId ?: return
        val current = mailbox
        if (persisted?.first == id && persisted?.second === current) return
        cache.save(id, current)
        persisted = id to current
    }

    /** Shows the selected account's in-memory mailbox, falling back to the offline copy. */
    private suspend fun activate(address: String?) {
        state.accountId?.let { mailboxes[it] = mailbox }
        val managed = provider as? AccountMailProvider
        val id = managed?.activeAccount?.id ?: address
        val restored = id?.let { mailboxes[it] ?: cache.load(it) } ?: MailboxState()
        update { copy(account = address, accountId = id, accounts = managed?.accounts.orEmpty(), mailbox = restored, attachments = null, draftId = id?.let { drafts[it]?.id }) }
    }

    private fun shownThisSession(id: String?): Boolean = id != null && (id == state.accountId || id in mailboxes)

    suspend fun signIn() {
        activate(provider.signIn())
        refresh()
    }

    suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?) {
        val managed = provider as? AccountMailProvider ?: throw MailProviderException(MailFailure.Authentication)
        activate(managed.signIn(kind, credentials))
        refresh()
    }

    suspend fun selectAccount(id: String) {
        val managed = provider as? AccountMailProvider ?: return
        managed.selectAccount(id)
        val shown = shownThisSession(managed.activeAccount?.id)
        activate(managed.activeAccount?.address)
        if (!shown || mailbox.loadedFolders.isEmpty()) refresh()
    }

    suspend fun signOut() {
        val removed = state.accountId
        provider.signOut()
        val managed = provider as? AccountMailProvider
        val shown = shownThisSession(managed?.activeAccount?.id)
        activate(managed?.activeAccount?.address)
        mailboxes.remove(removed)
        removed?.let { cache.delete(it) }
        if (state.account != null && (!shown || mailbox.loadedFolders.isEmpty())) refresh()
    }

    /** Applies server changes to loaded folders without enumerating folders again. */
    suspend fun syncChanges() { mailbox = provider.sync(mailbox).copy(folders = mailbox.folders) }

    suspend fun refresh(folder: Folder = Folder.Inbox) {
        // Publish changes before enumerating folders; mailbox navigation remains available.
        syncChanges()
        mailbox = mailbox.copy(folders = provider.loadFolders())
        if (folder != Folder.Starred && folder in mailbox.folders.map { it.folder }) mailbox = provider.loadFolder(mailbox, folder)
    }

    suspend fun openMessage(mail: Mail): Mail {
        val message = provider.loadMessage(mail)
        val full = if (message.hasAttachments) message.copy(attachments = provider.loadAttachments(message)) else message
        mailbox = mailbox.copy(messages = mailbox.messages.map { if (it.id == full.id) full else it })
        return full
    }

    /** Opens a message of the active account by ID, syncing once if background sync found it first; null if it is gone. */
    suspend fun openMessage(id: String): String? {
        val mail = mailbox.messages.find { it.id == id } ?: run { syncChanges(); mailbox.messages.find { it.id == id } } ?: return null
        return openMessage(mail).id
    }

    suspend fun toggleStar(id: String) {
        val mail = mailbox.messages.find { it.id == id } ?: return
        provider.setStarred(id, !mail.starred)
        mailbox = mailbox.toggleStar(id)
    }

    suspend fun setRead(id: String, read: Boolean) {
        provider.setRead(id, read)
        mailbox = mailbox.setRead(id, read)
    }

    suspend fun move(id: String, destination: Folder) {
        provider.move(id, destination)
        mailbox = mailbox.move(id, destination)
    }

    suspend fun loadFolder(folder: Folder) { mailbox = provider.loadFolder(mailbox, folder) }
    suspend fun loadMore(folder: Folder) { mailbox = provider.loadMore(mailbox, folder) }

    /** Starts a server search in [folder]; the virtual Starred folder only filters loaded messages. */
    suspend fun search(folder: Folder, query: String) {
        val terms = query.trim()
        if (terms.isEmpty() || folder == Folder.Starred) return
        mailbox = provider.search(mailbox, folder, terms, null)
    }

    suspend fun searchMore(folder: Folder, query: String) {
        val search = mailbox.searchFor(folder, query) ?: return
        mailbox = provider.search(mailbox, folder, search.query, search.next ?: return)
    }

    /**
     * Suggests contacts from the loaded mail at once, then adds the server's after a pause in typing.
     * Runs outside the operation queue, so a loading mailbox never delays suggestions.
     */
    fun searchContacts(query: String): Flow<List<Contact>> = flow {
        val account = state.accountId
        val messages = mailbox
        val local = withContext(Dispatchers.Default) { messages.contacts().matching(query) }
        emit(local.mergedWith(emptyList()))
        if (query.trim().length < 2) return@flow
        delay(300)
        if (account != state.accountId) return@flow
        val remote = try {
            provider.searchContacts(query.trim())
        } catch (_: MailProviderException) {
            // Suggestions are optional: offline or without the contacts permission the local ones remain.
            return@flow
        }
        if (account == state.accountId) emit(local.mergedWith(remote))
    }

    suspend fun send(content: Draft, attachments: List<OutgoingAttachment> = emptyList()) {
        val account = state.accountId
        draftGeneration++
        // Files and the original's recipients or attachments go through a server draft; keeping it after a failure lets the next attempt continue from it.
        val needsDraft = attachments.isNotEmpty() || content.source?.kind in setOf(DraftKind.ReplyAll, DraftKind.Forward)
        if (needsDraft && provider.savesDrafts && account != null && account !in drafts) {
            val id = provider.saveDraft(null, content)
            drafts[account] = ServerDraft(id, content)
            update { copy(draftId = id) }
        }
        val draft = account?.let(drafts::get)
        when {
            attachments.isNotEmpty() -> provider.sendWithAttachments(draft?.id, content, attachments)
            draft == null -> provider.send(content)
            else -> provider.sendDraft(draft.id, content)
        }
        endComposition(account, CompositionEnd.Sent)
        // Sent Items reloads when shown instead of refreshing every folder after each send.
        mailbox = mailbox.copy(loadedFolders = mailbox.loadedFolders - Folder.Sent, nextPages = mailbox.nextPages - Folder.Sent)
        if (draft != null) forgetDrafts()
    }

    /** Starts a new composition; its first autosave creates a new server draft. */
    fun newDraft() {
        state.accountId?.let(drafts::remove)
        draftGeneration++
        update { copy(draftStatus = null, draftId = null) }
    }

    /** Reattaches the composer to server draft [id] after the process was recreated, so autosaves keep updating it. */
    fun restoreDraft(id: String) {
        val account = state.accountId ?: return
        if (account in drafts) return
        drafts[account] = ServerDraft(id, null)
        update { copy(draftId = id) }
    }

    /** Deletes the server draft, if any; the composition ends only after the server confirms. */
    suspend fun discardDraft() {
        val account = state.accountId
        val draft = account?.let(drafts::get)
        draftGeneration++
        draft?.let { provider.deleteDraft(it.id) }
        endComposition(account, CompositionEnd.Discarded)
        if (draft != null) forgetDrafts()
    }

    private fun endComposition(account: String?, end: CompositionEnd) {
        account?.let(drafts::remove)
        // An autosave queued while the request was running would recreate the draft.
        draftGeneration++
        update { copy(draftStatus = null, draftId = null, endedComposition = EndedComposition(account, end)) }
    }

    fun composerCleared() { update { copy(endedComposition = null) } }

    /** Loads a message listed in Drafts for editing; autosaves and sending then replace that server draft. */
    suspend fun resumeDraft(mail: Mail): Mail {
        val account = state.accountId ?: throw MailProviderException(MailFailure.Authentication)
        val full = provider.loadMessage(mail)
        val id = provider.draftId(full)
        drafts[account] = ServerDraft(id, full.toDraft())
        draftGeneration++
        update { copy(draftStatus = DraftStatus.Saved, draftId = id) }
        return full
    }

    /**
     * Saves [draft] behind queued operations without marking the mailbox busy, so typing never disables the composer.
     * Writes are never cancelled or retried; autosaves queued before the composition changed are skipped.
     */
    fun autosave(draft: Draft) {
        val account = state.accountId ?: return
        if (!provider.savesDrafts || drafts[account]?.saved == draft) return
        val generation = draftGeneration
        update { copy(draftStatus = DraftStatus.Saving) }
        viewModelScope.launch {
            operations.withLock {
                if (generation != draftGeneration || account != state.accountId) return@withLock
                val status = try {
                    drafts[account] = ServerDraft(provider.saveDraft(drafts[account]?.id, draft), draft)
                    DraftStatus.Saved
                } catch (exception: MailProviderException) {
                    DraftStatus.Failed
                }
                if (generation == draftGeneration) update { copy(draftStatus = status, draftId = drafts[account]?.id) }
            }
        }
    }

    /** Drops the listed drafts after they changed on the server; Drafts reloads when shown. */
    fun forgetDrafts() {
        if (provider.savesDrafts) mailbox = mailbox.withoutFolder(Folder.Drafts)
    }

    /** Reloads the mailbox and the open message; returns the open message ID if it still exists. */
    suspend fun reload(folder: Folder, selectedId: String?): String? {
        refresh(folder)
        val selected = mailbox.messages.find { it.id == selectedId } ?: return null
        return openMessage(selected).id
    }
    suspend fun openAttachments(mail: Mail) {
        val files = provider.loadAttachments(mail)
        update { copy(attachments = mail to files) }
    }

    fun dismissAttachments() { update { copy(attachments = null) } }

    fun dismissFailure() { update { copy(failure = null) } }

    suspend fun openAttachment(attachment: MailAttachment) {
        val (mail, files) = state.attachments ?: return
        if (attachment !in files) throw MailProviderException(MailFailure.Rejected)
        openAttachment(mail.copy(attachments = files), attachment)
    }

    suspend fun openAttachment(mail: Mail, attachment: MailAttachment) {
        if (!attachment.cloudLink || attachment !in mail.attachments) validateAttachment(mail, attachment)
        trackDownload(mail, attachment) { provider.openAttachment(mail, attachment, it) }
        dismissAttachments()
    }

    suspend fun shareAttachment(mail: Mail, attachment: MailAttachment) {
        validateAttachment(mail, attachment)
        trackDownload(mail, attachment) { provider.shareAttachment(mail, attachment, it) }
        dismissAttachments()
    }

    /**
     * Downloads the image that [mail]'s HTML refers to as [contentId]; null when missing or unavailable, like any broken image.
     * ponytail: waits behind queued operations without marking the mailbox busy; use a separate lock if large images delay actions.
     */
    suspend fun inlineImage(mail: Mail, contentId: String): InlineImage? {
        val account = state.accountId
        return operations.withLock {
            if (account != state.accountId) return null
            try {
                val key = account to mail.id
                val files = inlineFiles?.takeIf { it.first == key }?.second
                    ?: provider.loadAttachments(mail).also { inlineFiles = key to it }
                val file = files.find { it.contentId == contentId && it.downloadable && it.contentType.startsWith("image/") } ?: return null
                InlineImage(provider.cacheAttachment(mail, file), file.contentType)
            } catch (_: MailProviderException) {
                null
            }
        }
    }

    fun prepareAttachmentSave(mail: Mail, attachment: MailAttachment) {
        validateAttachment(mail, attachment)
        pendingSave = Triple(state.accountId, mail, attachment)
    }

    suspend fun saveAttachment(destination: String?) {
        val pending = pendingSave ?: return
        pendingSave = null
        if (destination == null) return
        val (accountId, mail, attachment) = pending
        if (accountId != state.accountId) throw MailProviderException(MailFailure.Authentication)
        trackDownload(mail, attachment) { provider.saveAttachment(mail, attachment, destination, it) }
    }

    fun finishAttachmentSave(destination: String?) = perform { saveAttachment(destination) }

    private suspend fun trackDownload(mail: Mail, attachment: MailAttachment, transfer: suspend (onProgress: (Long) -> Unit) -> Unit) {
        update { copy(download = AttachmentDownload(mail.id, attachment.id, 0)) }
        try {
            transfer { bytes -> update { copy(download = download?.copy(bytes = bytes)) } }
        } finally { update { copy(download = null) } }
    }

    private fun validateAttachment(mail: Mail, attachment: MailAttachment) {
        if (!attachment.downloadable || attachment !in mail.attachments) throw MailProviderException(MailFailure.Rejected)
    }
}
