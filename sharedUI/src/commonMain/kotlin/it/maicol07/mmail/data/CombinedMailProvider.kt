package it.maicol07.mmail.data

/** Routes every operation through the selected provider; account IDs include the provider namespace. */
class CombinedMailProvider(
    val registry: ProviderRegistry,
    /** The last selected account ID, or [ALL_ACCOUNTS]. */
    private val savedAccount: () -> String?,
    private val saveAccount: (String?) -> Unit,
    /** Cleans up what needs the credentials of the selected account, which is about to be signed out. */
    private val beforeSignOut: suspend CombinedMailProvider.(MailAccount) -> Unit = {},
) : AccountMailProvider {
    override val kind: ProviderKind get() = selected?.kind ?: ProviderKind.Outlook
    private var selected: AccountMailProvider? = null
    private val current: AccountMailProvider get() = selected ?: throw MailProviderException(MailFailure.Authentication)
    override val configured: Boolean get() = registry.providers.any { it.configured }
    private fun MailAccount.qualified() = copy(id = "${provider.name}:$id")
    override val accounts: List<MailAccount> get() = registry.providers.flatMap { it.accounts }.map { it.qualified() }
    override val activeAccount: MailAccount? get() = selected?.activeAccount?.qualified()

    /** The first provider that could not restore its accounts; other providers stay usable. */
    var restoreFailure: MailProviderException? = null
        private set

    override suspend fun restoreAccount(): String? {
        restoreFailure = null
        for (provider in registry.providers) {
            try {
                provider.restoreAccount()
            } catch (exception: MailProviderException) {
                restoreFailure = restoreFailure ?: exception
            }
        }
        val saved = savedAccount()
        val account = accounts.find { it.id == saved } ?: accounts.firstOrNull() ?: return null
        if (saved == ALL_ACCOUNTS) {
            useAccount(account.id)
            allAccountsSelected = true
        } else selectAccount(account.id)
        return activeAccount?.address
    }

    override var allAccountsSelected: Boolean = false
        private set

    override fun selectAllAccounts() {
        allAccountsSelected = true
        saveAccount(ALL_ACCOUNTS)
    }

    override suspend fun selectAccount(id: String) {
        useAccount(id)
        saveSelection()
    }

    private fun saveSelection() {
        allAccountsSelected = false
        saveAccount(activeAccount?.id)
    }

    override fun providerOf(id: String): MailProvider = accounts.find { it.id == id }?.let { registry.provider(it.provider) } ?: this

    override suspend fun useAccount(id: String) {
        val account = accounts.find { it.id == id } ?: throw MailProviderException(MailFailure.Authentication)
        val provider = registry.provider(account.provider) ?: throw MailProviderException(MailFailure.Authentication)
        provider.selectAccount(id.substringAfter(':'))
        selected = provider
    }

    override suspend fun signIn(): String = signIn(selected?.kind ?: registry.providers.firstOrNull { it.configured }?.kind
        ?: throw MailProviderException(MailFailure.Authentication), null)
    override suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?): String {
        val provider = registry.provider(kind) ?: throw MailProviderException(MailFailure.Authentication)
        val address = provider.signIn(kind, credentials)
        selected = provider
        saveSelection()
        return address
    }

    override suspend fun signOut() {
        activeAccount?.let { beforeSignOut(this, it) }
        current.signOut()
        selected = selected?.takeIf { it.activeAccount != null } ?: registry.providers.firstOrNull { it.activeAccount != null }
        saveSelection()
    }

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
    override val forwardedContent: ForwardedContent get() = selected?.forwardedContent ?: super.forwardedContent
    override val savesDrafts: Boolean get() = selected?.savesDrafts == true
    override suspend fun saveDraft(id: String?, draft: Draft): String = current.saveDraft(id, draft)
    override suspend fun draftId(mail: Mail): String = current.draftId(mail)
    override suspend fun sendDraft(id: String, draft: Draft) = current.sendDraft(id, draft)
    override suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>) =
        current.sendWithAttachments(draftId, draft, attachments)
    override suspend fun deleteDraft(id: String) = current.deleteDraft(id)
    override suspend fun photoOf(accountId: String, address: String?): ByteArray? {
        val account = accounts.find { it.id == accountId } ?: throw MailProviderException(MailFailure.Authentication)
        return registry.provider(account.provider)?.photoOf(accountId.substringAfter(':'), address)
    }
    override suspend fun loadAttachments(mail: Mail): List<MailAttachment> = current.loadAttachments(mail)
    override suspend fun openAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) = current.openAttachment(mail, attachment, onProgress)
    override suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String, onProgress: (Long) -> Unit) = current.saveAttachment(mail, attachment, destination, onProgress)
    override suspend fun shareAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) = current.shareAttachment(mail, attachment, onProgress)
    override suspend fun cacheAttachment(mail: Mail, attachment: MailAttachment): String = current.cacheAttachment(mail, attachment)
}
