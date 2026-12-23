package it.maicol07.mmail.data

/** Identifies the view of every account where an account ID is expected; provider-qualified IDs always contain a colon. */
const val ALL_ACCOUNTS = "all"

/** A message with its owner; message IDs are only unique within an account. */
data class AccountMail(val accountId: String, val mail: Mail) {
    val key: String get() = messageKey(accountId, mail.id)
}

fun messageKey(accountId: String, messageId: String): String = "$accountId\n$messageId"

/** The mailboxes of one or more accounts shown as one list, without copying their messages. */
class MergedMailbox(
    private val mailboxes: Map<String, MailboxState>,
    /** Accounts whose last load failed; they neither page nor hold back the others. */
    private val stalled: Set<String>,
) {
    fun find(key: String?): AccountMail? = mailboxes.firstNotNullOfOrNull { (id, mailbox) ->
        mailbox.messages.find { messageKey(id, it.id) == key }?.let { AccountMail(id, it) }
    }

    fun mailbox(accountId: String): MailboxState = mailboxes[accountId] ?: MailboxState()

    /** Once submitted, paging continues the server search instead of the folder. */
    private fun isSearching(folder: Folder, query: String): Boolean = mailboxes.values.any { it.searchFor(folder, query) != null }

    /** The accounts that have another page of [folder] or of the submitted search. */
    fun withMore(folder: Folder, query: String): List<String> {
        val searching = isSearching(folder, query)
        return mailboxes.filter { (id, mailbox) ->
            id !in stalled && if (searching) mailbox.searchFor(folder, query)?.next != null else mailbox.hasMore(folder)
        }.keys.toList()
    }

    /** The accounts that have [folder] but have not loaded it yet. */
    fun toLoad(folder: Folder): List<String> = mailboxes.filter { (id, mailbox) ->
        id !in stalled && folder != Folder.Starred && folder !in mailbox.loadedFolders && mailbox.folders.any { it.folder == folder }
    }.keys.toList()

    /**
     * Newest first. Messages older than what another account has loaded so far wait for its next page, which would otherwise
     * be inserted above them. Starred and server searches do not page by date, so they show everything loaded.
     * ponytail: old Gmail search hits stay in the folder and lower its limit; track the paging position per folder if gaps matter.
     */
    fun messagesIn(folder: Folder, query: String, filter: MailFilter): List<AccountMail> {
        val limits = if (folder == Folder.Starred || isSearching(folder, query)) emptyMap() else withMore(folder, query).mapNotNull { id ->
            mailbox(id).messagesIn(folder, "", MailFilter.All).filterNot { it.readOnly }.mapNotNull { it.receivedAt }.minOrNull()?.let { id to it }
        }.toMap()
        return mailboxes.flatMap { (id, mailbox) ->
            val limit = (limits - id).values.maxOrNull() ?: Long.MIN_VALUE
            mailbox.messagesIn(folder, query, filter).filter { (it.receivedAt ?: Long.MIN_VALUE) >= limit }.map { AccountMail(id, it) }
        }.sortedByDescending { it.mail.receivedAt ?: Long.MIN_VALUE }
    }

    /** Unread totals and availability of the standard folders for the navigation; custom folders belong to one account. */
    fun folderSummary(): MailboxState = MailboxState(
        folders = Folder.entries.map { folder -> AccountFolder(folder, "", unreadCount = mailboxes.values.sumOf { it.unreadIn(folder) }) },
        unavailableFolders = Folder.entries.filterTo(mutableSetOf()) { folder -> mailboxes.isNotEmpty() && mailboxes.values.all { folder in it.unavailableFolders } },
    )
}
