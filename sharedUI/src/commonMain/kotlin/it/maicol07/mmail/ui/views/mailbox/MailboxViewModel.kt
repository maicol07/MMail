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
    /** The mailboxes opened in this session, by account ID. */
    val mailboxes: Map<String, MailboxState> = emptyMap(),
    /** The selected account, which also sends new messages by default while [allAccounts] are shown. */
    val account: String? = null,
    val accountId: String? = null,
    val allAccounts: Boolean = false,
    val accounts: List<MailAccount> = emptyList(),
    val restored: Boolean = false,
    val busy: Boolean = false,
    val failure: MailFailure? = null,
    /** Accounts that failed to load while the others went on, until dismissed. */
    val accountFailures: Map<String, MailFailure> = emptyMap(),
    /** Accounts that stopped paging after a failure, until they load again. */
    val stalled: Set<String> = emptySet(),
    val attachments: Pair<Mail, List<MailAttachment>>? = null,
    val attachmentsAccountId: String? = null,
    val download: AttachmentDownload? = null,
    val draftStatus: DraftStatus? = null,
    /** The server draft being edited in this view. */
    val draftId: String? = null,
    /** Set until the composer of that view is cleared, even by a screen recreated while the message was being sent. */
    val endedComposition: EndedComposition? = null,
    /** Set when an account was connected until the add-account screens are closed, even by an activity recreated during the sign-in. */
    val signedIn: Boolean = false,
    /** Keys of the selected list rows; kept here because a large selection does not fit the saved instance state. */
    val selection: Set<String> = emptySet(),
    /** Messages that the last bulk action did not change, until dismissed. */
    val bulkFailures: List<BulkFailure> = emptyList(),
    /** Keys of the messages shown from the offline copy because the server could not be reached or refused to load them. */
    val outdated: Set<String> = emptySet(),
) {
    /** The selected account's mailbox. */
    val mailbox: MailboxState get() = mailboxes[accountId] ?: MailboxState()
    /** Identifies what is shown, an account or [ALL_ACCOUNTS]; each view keeps its own screen state and composition. */
    val viewId: String? get() = if (allAccounts) ALL_ACCOUNTS else accountId
    val shownAccountIds: List<String> get() = if (allAccounts) accounts.map { it.id } else listOfNotNull(accountId)
}

/** A null [failure] means that the message was not attempted because its account stopped responding. */
data class BulkFailure(val item: AccountMail, val failure: MailFailure?)

/** Failures that would repeat for every other message of the account. */
private val AccountWideFailures = setOf(MailFailure.Authentication, MailFailure.Network, MailFailure.Throttled)

data class EndedComposition(val viewId: String?, val end: CompositionEnd)

enum class CompositionEnd { Sent, Discarded }

/** The attachment being downloaded; attachment IDs are only unique within their message. */
data class AttachmentDownload(val mailId: String, val attachmentId: String, val bytes: Long, val accountId: String?) {
    fun bytesFor(mail: Mail, attachment: MailAttachment): Long? = bytes.takeIf { mail.id == mailId && attachment.id == attachmentId }
}

enum class DraftStatus { Saving, Saved, Failed }

/** A server draft and the content it last received, unknown after the process was recreated. */
private data class ServerDraft(val accountId: String, val id: String, val saved: Draft?)

class MailboxViewModel(
    val provider: MailProvider, private val cache: MailboxCache, refreshOnStart: Boolean = true,
) : StateViewModel<MailboxUiState>(MailboxUiState()) {
    private var pendingSave: Triple<String?, Mail, MailAttachment>? = null
    /** Accounts already shown in this session; the others are refreshed when shown. */
    private val shown = mutableSetOf<String>()
    /** The account that the running operation acts on, when it is not the selected one. */
    private var operating: String? = null
    private val currentAccountId: String? get() = operating ?: state.accountId
    /** Attachments of the last message that asked for inline images, by account and message ID. */
    private var inlineFiles: Pair<Pair<String?, String>, List<MailAttachment>>? = null
    /** What the cache holds, by account. */
    private val persisted = mutableMapOf<String, MailboxState>()
    private val operations = Mutex()
    /** The server draft being edited, per view. */
    private val drafts = mutableMapOf<String, ServerDraft>()
    /** Changes when a composition starts or is sent, so autosaves queued earlier are skipped. */
    private var draftGeneration = 0
    // Only touched from the main dispatcher used by viewModelScope.
    private var pending = 0
    /** The mailbox of the account the running operation acts on, or of the selected one. */
    var mailbox: MailboxState
        get() = state.mailboxes[currentAccountId] ?: MailboxState()
        set(value) {
            val id = currentAccountId ?: return
            update { copy(mailboxes = mailboxes + (id to value)) }
        }

    init {
        perform {
            val address = try {
                provider.restoreAccount().also { address ->
                    // Never publish the single account first: its short-lived screen would consume a request to open a message.
                    activate(address, all = (provider as? AccountMailProvider)?.allAccountsSelected == true)
                    if (state.allAccounts) showAllAccounts()
                }
            } finally {
                update { copy(restored = true) }
            }
            if (refreshOnStart) {
                if (state.allAccounts) performOnEach(state.shownAccountIds) { refresh() } else if (address != null) refresh()
            }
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

    /**
     * Runs [operation] for each account in turn, so one that fails or was removed does not stop the others.
     * Operations queued meanwhile run between two accounts instead of waiting for all of them.
     */
    fun performOnEach(accountIds: List<String>, operation: suspend (accountId: String) -> Unit) {
        if (accountIds.isEmpty()) return
        pending++
        update { copy(busy = true, failure = null) }
        viewModelScope.launch {
            try {
                for (id in accountIds) operations.withLock {
                    if (id != state.accountId && state.accounts.none { it.id == id }) return@withLock
                    try {
                        onAccount(id) { operation(id) }
                        update { copy(accountFailures = accountFailures - id, stalled = stalled - id) }
                    } catch (exception: MailProviderException) {
                        update {
                            if (allAccounts) copy(accountFailures = accountFailures + (id to exception.failure), stalled = stalled + id)
                            else copy(failure = exception.failure)
                        }
                    } finally { persist() }
                }
            } finally {
                pending--
                update { copy(busy = pending > 0) }
            }
        }
    }

    /**
     * Queues [action] for each of [items], one at a time as their owning account. A rejected message does not stop the others;
     * failures go to [MailboxUiState.bulkFailures]. [onFinished] receives the changed messages and those left as they were.
     * ponytail: one request per message, add batch calls to [MailProvider] if large selections are too slow.
     */
    fun performBulk(items: List<AccountMail>, onFinished: (changed: List<AccountMail>, failed: List<AccountMail>) -> Unit, action: suspend (Mail) -> Unit) {
        if (items.isEmpty()) return
        perform {
            update { copy(bulkFailures = emptyList()) }
            val changed = mutableListOf<AccountMail>()
            val failures = mutableListOf<BulkFailure>()
            for ((id, owned) in items.groupBy { it.accountId }) {
                val remaining = ArrayDeque(owned)
                var stopped = false
                try {
                    onAccount(id) {
                        while (remaining.isNotEmpty() && !stopped) {
                            val item = remaining.removeFirst()
                            try {
                                action(item.mail)
                                changed += item
                            } catch (exception: MailProviderException) {
                                failures += BulkFailure(item, exception.failure)
                                stopped = exception.failure in AccountWideFailures
                            }
                        }
                    }
                    failures += remaining.map { BulkFailure(it, null) }
                } catch (exception: MailProviderException) {
                    // The account itself could not be selected.
                    failures += remaining.map { BulkFailure(it, exception.failure) }
                }
            }
            update { copy(bulkFailures = failures) }
            onFinished(changed, failures.map { it.item })
        }
    }

    fun select(rowKeys: Set<String>) { update { copy(selection = rowKeys) } }

    fun dismissBulkFailures() { update { copy(bulkFailures = emptyList()) } }

    /** Runs [operation] as account [id], then selects the previous account again. Call it only from a queued operation. */
    suspend fun <T> onAccount(id: String?, operation: suspend () -> T): T {
        val managed = provider as? AccountMailProvider
        val selected = state.accountId
        if (managed == null || id == null || selected == null || id == selected) return operation()
        if (state.accounts.none { it.id == id }) throw MailProviderException(MailFailure.Authentication)
        ensureLoaded(id)
        operating = id
        try {
            managed.useAccount(id)
            return operation()
        } finally {
            operating = null
            managed.useAccount(selected)
        }
    }

    /** Capabilities of the provider of [accountId], which may not be the selected one. */
    fun providerOf(accountId: String?): MailProvider = accountId?.let { (provider as? AccountMailProvider)?.providerOf(it) } ?: provider

    /** Saves the mailboxes changed by an operation, including partially completed ones. */
    private suspend fun persist() {
        for ((id, current) in state.mailboxes) {
            if (persisted[id] === current) continue
            cache.save(id, current)
            persisted[id] = current
        }
    }

    /** Falls back to the offline copy of a mailbox not opened in this session. */
    private suspend fun ensureLoaded(id: String) {
        if (id in state.mailboxes) return
        val restored = cache.load(id) ?: MailboxState()
        persisted[id] = restored
        update { copy(mailboxes = mailboxes + (id to restored)) }
    }

    /** Shows the provider's selected account, or keeps showing [all] accounts while there are at least two. */
    private suspend fun activate(address: String?, all: Boolean) {
        val managed = provider as? AccountMailProvider
        val id = managed?.activeAccount?.id ?: address
        val accounts = managed?.accounts.orEmpty()
        id?.let { ensureLoaded(it); shown += it }
        update { copy(account = address, accountId = id, accounts = accounts, allAccounts = all && accounts.size > 1, attachments = null, selection = emptySet(), bulkFailures = emptyList()) }
        update { copy(draftId = drafts[viewId]?.id) }
        if (state.allAccounts) managed?.selectAllAccounts()
    }

    /** Shows the offline copies of every account and returns the accounts that need a refresh. */
    private suspend fun showAllAccounts(): List<String> {
        val ids = state.accounts.map { it.id }
        ids.forEach { ensureLoaded(it) }
        update { copy(selection = emptySet(), bulkFailures = emptyList()) }
        update { copy(allAccounts = true, attachments = null, accountFailures = emptyMap(), stalled = emptySet(), draftId = drafts[ALL_ACCOUNTS]?.id) }
        val outdated = ids.filter { it !in shown || state.mailboxes[it]?.loadedFolders.isNullOrEmpty() }
        shown += ids
        return outdated
    }

    suspend fun selectAllAccounts() {
        val managed = provider as? AccountMailProvider ?: return
        if (state.accounts.size < 2) return
        managed.selectAllAccounts()
        performOnEach(showAllAccounts()) { refresh() }
    }

    suspend fun signIn() {
        activate(provider.signIn(), state.allAccounts)
        refresh()
    }

    suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?) {
        val managed = provider as? AccountMailProvider ?: throw MailProviderException(MailFailure.Authentication)
        activate(managed.signIn(kind, credentials), state.allAccounts)
        update { copy(signedIn = true) }
        refresh()
    }

    fun signInHandled() { update { copy(signedIn = false) } }

    /** Shows only account [id]. */
    suspend fun selectAccount(id: String) = selectAccount(id, all = false)

    /** Selects account [id], e.g. in settings, without leaving the view of all accounts. */
    suspend fun manageAccount(id: String) = selectAccount(id, state.allAccounts)

    private suspend fun selectAccount(id: String, all: Boolean) {
        val managed = provider as? AccountMailProvider ?: return
        managed.selectAccount(id)
        val outdated = managed.activeAccount?.id !in shown
        activate(managed.activeAccount?.address, all)
        if (outdated || mailbox.loadedFolders.isEmpty()) refresh()
    }

    suspend fun signOut() {
        val removed = state.accountId
        provider.signOut()
        val managed = provider as? AccountMailProvider
        val outdated = managed?.activeAccount?.id !in shown
        activate(managed?.activeAccount?.address, state.allAccounts)
        if (removed != null) {
            shown -= removed
            persisted -= removed
            drafts.values.removeAll { it.accountId == removed }
            update { copy(mailboxes = mailboxes - removed, accountFailures = accountFailures - removed, stalled = stalled - removed) }
            cache.delete(removed)
        }
        if (state.account != null && (outdated || mailbox.loadedFolders.isEmpty())) refresh()
    }

    /** Applies server changes to loaded folders without enumerating folders again. */
    suspend fun syncChanges() { mailbox = provider.sync(mailbox).copy(folders = mailbox.folders) }

    suspend fun refresh(folder: Folder = Folder.Inbox) {
        // Publish changes before enumerating folders; mailbox navigation remains available.
        syncChanges()
        mailbox = mailbox.copy(folders = provider.loadFolders())
        if (folder != Folder.Starred && folder in mailbox.folders.map { it.folder }) mailbox = provider.loadFolder(mailbox, folder)
    }

    /** Loads [mail] from the server and stores it; fails when offline, even if there is a copy. */
    suspend fun openMessage(mail: Mail): Mail {
        val message = provider.loadMessage(mail)
        // Search hits of read-only providers are never cached, so they always need the server.
        val full = (if (message.hasAttachments) message.copy(attachments = provider.loadAttachments(message)) else message).copy(opened = !mail.readOnly)
        val key = messageKey(currentAccountId.orEmpty(), mail.id)
        mailbox = mailbox.copy(messages = mailbox.messages.map { if (it.id == full.id) full else it })
        update { copy(outdated = outdated - key) }
        return full
    }

    /** Refreshes [mail] for reading. When that fails, a message opened before stays readable and is marked as [MailboxUiState.outdated]. */
    suspend fun readMessage(mail: Mail) {
        try {
            openMessage(mail)
        } catch (exception: MailProviderException) {
            val offline = exception.failure == MailFailure.Network
            if (!mail.opened) throw if (offline) MailProviderException(MailFailure.NotDownloaded, exception) else exception
            val key = messageKey(currentAccountId.orEmpty(), mail.id)
            update { copy(outdated = outdated + key) }
            if (!offline) throw exception
        }
    }

    /**
     * Reads a message of the current account by ID, syncing once if background sync found it first; does nothing if it is gone.
     * [onReady] runs as soon as there is something to show, before refreshing an offline copy.
     */
    suspend fun readMessage(id: String, onReady: () -> Unit) {
        val mail = mailbox.messages.find { it.id == id } ?: run { syncChanges(); mailbox.messages.find { it.id == id } } ?: return
        if (mail.opened) onReady()
        readMessage(mail)
        if (!mail.opened) onReady()
    }

    suspend fun toggleStar(id: String) {
        val mail = mailbox.messages.find { it.id == id } ?: return
        provider.setStarred(id, !mail.starred)
        mailbox = mailbox.toggleStar(id)
    }

    /** Does nothing when the message already is as asked, unlike [toggleStar]. */
    suspend fun setStarred(id: String, starred: Boolean) {
        if (mailbox.messages.find { it.id == id }?.starred != starred) toggleStar(id)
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
     * Suggests contacts from the loaded mail of [accountId] at once, then adds the server's after a pause in typing.
     * Runs outside the operation queue, so a loading mailbox never delays suggestions; while all accounts are shown,
     * only the server's wait for it, because queued operations change the provider's account.
     */
    fun searchContacts(query: String, accountId: String? = state.accountId): Flow<List<Contact>> = flow {
        val view = state.viewId
        val messages = state.mailboxes[accountId] ?: MailboxState()
        val local = withContext(Dispatchers.Default) { messages.contacts().matching(query) }
        emit(local.mergedWith(emptyList()))
        if (query.trim().length < 2) return@flow
        delay(300)
        if (view != state.viewId) return@flow
        val remote = try {
            if (state.allAccounts) operations.withLock { onAccount(accountId) { provider.searchContacts(query.trim()) } }
            else provider.searchContacts(query.trim())
        } catch (_: MailProviderException) {
            // Suggestions are optional: offline or without the contacts permission the local ones remain.
            return@flow
        }
        if (view == state.viewId) emit(local.mergedWith(remote))
    }

    suspend fun send(content: Draft, attachments: List<OutgoingAttachment> = emptyList()) {
        val account = currentAccountId
        val view = state.viewId
        draftGeneration++
        // Files and the original's recipients or attachments go through a server draft; keeping it after a failure lets the next attempt continue from it.
        val needsDraft = attachments.isNotEmpty() || content.source?.kind in setOf(DraftKind.ReplyAll, DraftKind.Forward)
        if (needsDraft && provider.savesDrafts && account != null && view != null && view !in drafts) {
            val id = provider.saveDraft(null, content)
            drafts[view] = ServerDraft(account, id, content)
            update { copy(draftId = id) }
        }
        val draft = drafts[view]
        when {
            attachments.isNotEmpty() -> provider.sendWithAttachments(draft?.id, content, attachments)
            draft == null -> provider.send(content)
            else -> provider.sendDraft(draft.id, content)
        }
        endComposition(view, CompositionEnd.Sent)
        // Sent Items reloads when shown instead of refreshing every folder after each send.
        mailbox = mailbox.copy(loadedFolders = mailbox.loadedFolders - Folder.Sent, nextPages = mailbox.nextPages - Folder.Sent)
        if (draft != null) forgetDrafts()
    }

    /** Starts a new composition; its first autosave creates a new server draft. */
    fun newDraft() {
        drafts.remove(state.viewId)
        draftGeneration++
        update { copy(draftStatus = null, draftId = null) }
    }

    /** Reattaches the composer to server draft [id] after the process was recreated, so autosaves keep updating it. */
    fun restoreDraft(id: String, accountId: String? = state.accountId) {
        val view = state.viewId ?: return
        if (accountId == null || view in drafts) return
        drafts[view] = ServerDraft(accountId, id, null)
        update { copy(draftId = id) }
    }

    /** Deletes the server draft, if any; the composition ends only after the server confirms. */
    suspend fun discardDraft() {
        val view = state.viewId
        val draft = drafts[view]
        draftGeneration++
        draft?.let { provider.deleteDraft(it.id) }
        endComposition(view, CompositionEnd.Discarded)
        if (draft != null) forgetDrafts()
    }

    private fun endComposition(view: String?, end: CompositionEnd) {
        drafts.remove(view)
        // An autosave queued while the request was running would recreate the draft.
        draftGeneration++
        update { copy(draftStatus = null, draftId = null, endedComposition = EndedComposition(view, end)) }
    }

    fun composerCleared() { update { copy(endedComposition = null) } }

    /** Loads a message listed in Drafts for editing; autosaves and sending then replace that server draft. */
    suspend fun resumeDraft(mail: Mail): Mail {
        val account = currentAccountId ?: throw MailProviderException(MailFailure.Authentication)
        val view = state.viewId ?: throw MailProviderException(MailFailure.Authentication)
        val full = provider.loadMessage(mail)
        val id = provider.draftId(full)
        drafts[view] = ServerDraft(account, id, full.toDraft())
        draftGeneration++
        update { copy(draftStatus = DraftStatus.Saved, draftId = id) }
        return full
    }

    /**
     * Saves [draft] behind queued operations without marking the mailbox busy, so typing never disables the composer.
     * Writes are never cancelled or retried; autosaves queued before the composition changed are skipped.
     */
    fun autosave(draft: Draft, accountId: String? = state.accountId) {
        val view = state.viewId ?: return
        if (accountId == null || !providerOf(accountId).savesDrafts || drafts[view]?.saved == draft) return
        val generation = draftGeneration
        update { copy(draftStatus = DraftStatus.Saving) }
        viewModelScope.launch {
            operations.withLock {
                if (generation != draftGeneration || view != state.viewId) return@withLock
                val status = try {
                    drafts[view] = ServerDraft(accountId, onAccount(accountId) { provider.saveDraft(drafts[view]?.id, draft) }, draft)
                    DraftStatus.Saved
                } catch (exception: MailProviderException) {
                    DraftStatus.Failed
                }
                if (generation == draftGeneration) update { copy(draftStatus = status, draftId = drafts[view]?.id) }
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
        val account = currentAccountId
        update { copy(attachments = mail to files, attachmentsAccountId = account) }
    }

    fun dismissAttachments() { update { copy(attachments = null) } }

    fun dismissFailure() { update { copy(failure = null) } }

    fun dismissAccountFailure(accountId: String) { update { copy(accountFailures = accountFailures - accountId) } }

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
    suspend fun inlineImage(mail: Mail, contentId: String, accountId: String? = state.accountId): InlineImage? {
        val view = state.viewId
        return operations.withLock {
            if (view != state.viewId) return null
            try {
                onAccount(accountId) {
                    val key = accountId to mail.id
                    val files = inlineFiles?.takeIf { it.first == key }?.second
                        ?: provider.loadAttachments(mail).also { inlineFiles = key to it }
                    files.find { it.contentId == contentId && it.downloadable && it.contentType.startsWith("image/") }
                        ?.let { InlineImage(provider.cacheAttachment(mail, it), it.contentType) }
                }
            } catch (_: MailProviderException) {
                null
            }
        }
    }

    fun prepareAttachmentSave(mail: Mail, attachment: MailAttachment) {
        validateAttachment(mail, attachment)
        pendingSave = Triple(currentAccountId, mail, attachment)
    }

    suspend fun saveAttachment(destination: String?) {
        val pending = pendingSave ?: return
        pendingSave = null
        if (destination == null) return
        val (accountId, mail, attachment) = pending
        if (!state.allAccounts && accountId != state.accountId) throw MailProviderException(MailFailure.Authentication)
        onAccount(accountId) { trackDownload(mail, attachment) { provider.saveAttachment(mail, attachment, destination, it) } }
    }

    fun finishAttachmentSave(destination: String?) = perform { saveAttachment(destination) }

    private suspend fun trackDownload(mail: Mail, attachment: MailAttachment, transfer: suspend (onProgress: (Long) -> Unit) -> Unit) {
        val account = currentAccountId
        update { copy(download = AttachmentDownload(mail.id, attachment.id, 0, account)) }
        try {
            transfer { bytes -> update { copy(download = download?.copy(bytes = bytes)) } }
        } finally { update { copy(download = null) } }
    }

    private fun validateAttachment(mail: Mail, attachment: MailAttachment) {
        if (!attachment.downloadable || attachment !in mail.attachments) throw MailProviderException(MailFailure.Rejected)
    }
}
