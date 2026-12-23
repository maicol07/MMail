package it.maicol07.mmail.data

/** Identifies the view of every account where an account ID is expected; provider-qualified IDs always contain a colon. */
const val ALL_ACCOUNTS = "all"

/** A message with its owner; message IDs are only unique within an account. */
data class AccountMail(val accountId: String, val mail: Mail) {
    val key: String get() = messageKey(accountId, mail.id)

    /** Identifies the list row of this message: its conversation when [threaded], otherwise the message itself. */
    fun rowKey(threaded: Boolean): String = mail.conversationId?.takeIf { threaded }?.let { messageKey(accountId, "conversation:$it") } ?: key
}

/** A list row: the newest message matching the list, and every message of its conversation in the listed folder, newest first. */
data class Conversation(val key: String, val shown: AccountMail, val messages: List<Mail>) {
    val unread: Boolean get() = messages.any { it.unread }

    /** What a bulk move to [destination] changes; sent replies reach Inbox only when the row has nothing else. */
    fun messagesToMove(destination: Folder): List<Mail> {
        val movable = messages.filter { !it.readOnly && it.folder != destination }
        return if (destination == Folder.Inbox) movable.filter { it.folder != Folder.Sent }.ifEmpty { movable } else movable
    }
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

    /** Groups [messagesIn] by conversation when [threaded], otherwise returns one row per message. */
    fun conversationsIn(folder: Folder, query: String, filter: MailFilter, threaded: Boolean): List<Conversation> {
        val members = if (!threaded) emptyMap() else mailboxes.flatMap { (id, mailbox) ->
            mailbox.messagesIn(folder, "", MailFilter.All).map { AccountMail(id, it) }
        }.groupBy({ it.rowKey(true) }, { it.mail })
        return messagesIn(folder, query, filter).distinctBy { it.rowKey(threaded) }.map { item ->
            val key = item.rowKey(threaded)
            Conversation(key, item, members[key] ?: listOf(item.mail))
        }
    }

    /** The messages that actions on the open [item] affect: its conversation in [folder]. */
    fun conversationIn(folder: Folder, item: AccountMail, threaded: Boolean): List<Mail> =
        mailbox(item.accountId).messagesIn(folder, "", MailFilter.All)
            .filter { AccountMail(item.accountId, it).rowKey(threaded) == item.rowKey(threaded) }.ifEmpty { listOf(item.mail) }

    /** The loaded conversation of [item] across folders, newest first; trash and drafts appear only when opened from there. */
    fun thread(item: AccountMail, threaded: Boolean): List<Mail> = mailbox(item.accountId).messages.filter {
        it.id == item.mail.id || AccountMail(item.accountId, it).rowKey(threaded) == item.rowKey(threaded) &&
            (it.folder == item.mail.folder || it.folder != Folder.Trash && it.folder != Folder.Drafts)
    }.sortedByDescending { it.receivedAt ?: Long.MIN_VALUE }

    /** Unread totals and availability of the standard folders for the navigation; custom folders belong to one account. */
    fun folderSummary(): MailboxState = MailboxState(
        folders = Folder.entries.map { folder -> AccountFolder(folder, "", unreadCount = mailboxes.values.sumOf { it.unreadIn(folder) }) },
        unavailableFolders = Folder.entries.filterTo(mutableSetOf()) { folder -> mailboxes.isNotEmpty() && mailboxes.values.all { folder in it.unavailableFolders } },
    )
}
