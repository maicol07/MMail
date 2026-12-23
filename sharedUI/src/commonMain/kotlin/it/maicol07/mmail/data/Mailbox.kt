package it.maicol07.mmail.data

data class Folder(val id: String) {
    init { require(id.isNotBlank()) }

    companion object {
        val Inbox = Folder("inbox")
        val Starred = Folder("virtual:starred")
        val Sent = Folder("sentitems")
        val Drafts = Folder("drafts")
        val Archive = Folder("archive")
        val Trash = Folder("deleteditems")
        val Junk = Folder("junkemail")
        val entries = listOf(Inbox, Starred, Sent, Drafts, Archive, Trash, Junk)
    }
}

data class AccountFolder(
    val folder: Folder,
    val name: String,
    val parent: Folder? = null,
    /** Null when the server does not report it; [MailboxState.unreadIn] then counts loaded messages. */
    val unreadCount: Int? = 0,
)

fun folderPath(folder: Folder, folders: List<AccountFolder>): String =
    generateSequence(folders.find { it.folder == folder }) { current -> folders.find { it.folder == current.parent } }
        .map { it.name }.toList().asReversed().joinToString(" / ")
enum class MailFilter { All, Unread, Attachments }

/** What swiping a message row does; stored by name. */
enum class SwipeAction { None, Archive, Delete, ToggleRead, ToggleStar }

data class Mail(
    val id: String,
    val sender: String,
    val address: String,
    val subject: String,
    val body: String,
    val folder: Folder = Folder.Inbox,
    val unread: Boolean = false,
    val starred: Boolean = false,
    val hasAttachments: Boolean = false,
    val recipient: String = "",
    val webLink: String = "",
    val htmlBody: String? = null,
    val labels: Set<Folder> = emptySet(),
    val attachments: List<MailAttachment> = emptyList(),
    /** Epoch milliseconds when the server received the message, if known. */
    val receivedAt: Long? = null,
    /** A server search hit that the provider can open but not modify; never persisted. */
    val readOnly: Boolean = false,
    /** Known only after opening the message and never persisted; reload it before relying on the copies. */
    val cc: String = "",
    val bcc: String = "",
    /** The server's thread ID, or the Message-ID that started the thread on IMAP; opaque and only unique within an account. */
    val conversationId: String? = null,
    /** The full content was loaded, so [body] is not just a preview and the message can be read offline. */
    val opened: Boolean = false,
)

/** Server-side search results merged into the mailbox for [folder] and the trimmed [query]; [next] continues paging. */
data class ServerSearch(val folder: Folder, val query: String, val next: String?)

data class MailboxState(
    val messages: List<Mail> = emptyList(),
    val nextPages: Map<Folder, String> = emptyMap(),
    val folders: List<AccountFolder> = emptyList(),
    val loadedFolders: Set<Folder> = emptySet(),
    val unavailableFolders: Set<Folder> = emptySet(),
    val search: ServerSearch? = null,
    /** Per-folder change cursors (Graph delta links, EAS sync keys); opaque to everything but the provider. */
    val syncCursors: Map<Folder, String> = emptyMap(),
    /** Mailbox-wide change cursor (Gmail history ID). */
    val mailboxSyncCursor: String? = null,
) {
    fun searchFor(folder: Folder, query: String): ServerSearch? = search?.takeIf { it.folder == folder && it.query == query.trim() }

    /** Adds search hits without replacing messages already loaded, which may carry opened bodies. */
    fun withSearchResults(folder: Folder, query: String, results: List<Mail>, next: String?): MailboxState =
        copy(messages = (messages + results).distinctBy { it.id }, search = ServerSearch(folder, query, next))

    fun hasMore(folder: Folder): Boolean = if (folder == Folder.Starred) nextPages.keys.any { it != Folder.Trash } else folder in nextPages

    fun messagesIn(folder: Folder, query: String, filter: MailFilter): List<Mail> = messages.filter { mail ->
        val inFolder = if (folder == Folder.Starred) mail.starred && mail.folder != Folder.Trash
            else (mail.folder == folder || folder in mail.labels) && (mail.folder != Folder.Trash || folder == Folder.Trash)
        inFolder && (query.isBlank() || listOf(mail.sender, mail.address, mail.subject, mail.body, mail.recipient)
            .any { it.contains(query.trim(), ignoreCase = true) }) && when (filter) {
            MailFilter.All -> true
            MailFilter.Unread -> mail.unread
            MailFilter.Attachments -> mail.hasAttachments
        }
    }.sortedByDescending { it.receivedAt ?: Long.MIN_VALUE }

    /** The server's unread total, or the loaded unread messages where it has none; search hits are not synced, so they do not count. */
    fun unreadIn(folder: Folder): Int = folders.find { it.folder == folder }?.unreadCount
        ?: messagesIn(folder, "", MailFilter.Unread).count { !it.readOnly }

    /** Adds or replaces [upserts] after dropping messages matching [removed]; replaced summaries keep content already opened. */
    fun withChanges(upserts: List<Mail>, removed: (Mail) -> Boolean): MailboxState {
        val updates = upserts.associateBy { it.id }
        val kept = messages.filterNot(removed).map { old ->
            updates[old.id]?.copy(body = old.body, htmlBody = old.htmlBody, attachments = old.attachments, opened = old.opened) ?: old
        }
        val keptIds = kept.mapTo(HashSet()) { it.id }
        return copy(messages = kept + upserts.filter { it.id !in keptIds }.distinctBy { it.id })
    }

    /** Unread Inbox messages in this mailbox that [previous] did not contain and that are newer than anything it had. */
    fun newInboxMail(previous: MailboxState): List<Mail> {
        val known = previous.messages.mapTo(HashSet()) { it.id }
        val newest = previous.messages.maxOfOrNull { it.receivedAt ?: Long.MIN_VALUE } ?: Long.MIN_VALUE
        return messages.filter { mail ->
            mail.isUnreadInInbox() && mail.id !in known && (mail.receivedAt ?: Long.MIN_VALUE) > newest
        }.sortedByDescending { it.receivedAt }
    }

    /** IDs of loaded messages that no longer deserve a new-mail notification: read, or moved out of Inbox. */
    fun handledIds(): Set<String> = messages.filterNot { it.isUnreadInInbox() }.mapTo(HashSet()) { it.id }

    private fun Mail.isUnreadInInbox(): Boolean = unread && (folder == Folder.Inbox || Folder.Inbox in labels)

    /** Forgets [folder]'s messages and cursors so it reloads from the server when shown. */
    fun withoutFolder(folder: Folder): MailboxState = copy(
        messages = messages.filterNot { it.folder == folder }, loadedFolders = loadedFolders - folder,
        nextPages = nextPages - folder, syncCursors = syncCursors - folder,
    )

    fun setRead(id: String, read: Boolean): MailboxState = copy(messages = messages.map { if (it.id == id) it.copy(unread = !read) else it })
    fun toggleStar(id: String): MailboxState = copy(messages = messages.map { if (it.id == id) it.copy(starred = !it.starred) else it })
    /** Where messages listed in [current] can be moved; providers do not accept received mail in Sent or Drafts. */
    fun moveDestinations(current: Folder): List<Folder> =
        (listOf(Folder.Inbox, Folder.Archive, Folder.Junk, Folder.Trash) - unavailableFolders + folders.map { it.folder }).distinct() -
            setOf(current, Folder.Starred, Folder.Sent, Folder.Drafts)
    fun canSwipe(action: SwipeAction, mail: Mail): Boolean = !mail.readOnly && when (action) {
        SwipeAction.None -> false
        SwipeAction.Archive -> Folder.Archive !in unavailableFolders && mail.folder != Folder.Archive && mail.folder != Folder.Trash
        SwipeAction.Delete -> Folder.Trash !in unavailableFolders && mail.folder != Folder.Trash
        SwipeAction.ToggleRead, SwipeAction.ToggleStar -> true
    }
    fun move(id: String, folder: Folder): MailboxState = copy(messages = messages.map {
        if (it.id == id) it.copy(folder = folder, labels = if (it.labels.isEmpty()) emptySet() else (it.labels - setOf(Folder.Inbox, Folder.Archive, Folder.Trash, Folder.Junk)) + folder) else it
    })
}

/** The messages that a conversation action moves to [destination]; restoring to Inbox leaves sent messages where they are. */
fun List<Mail>.movableTo(destination: Folder): List<Mail> = filter {
    !it.readOnly && it.folder != destination && (destination != Folder.Inbox || it.folder == Folder.Archive || it.folder == Folder.Trash)
}

fun Mail.replySubject(): String = if (subject.startsWith("Re:", ignoreCase = true)) subject else "Re: $subject"
fun Mail.forwardSubject(): String = if (listOf("Fwd:", "Fw:").any { subject.startsWith(it, ignoreCase = true) }) subject else "Fwd: $subject"

/**
 * To and Cc of a reply to everyone, without duplicates or the [own] address.
 * ponytail: aliases of the account are not known, so they stay; filter them too if a provider exposes them.
 */
fun Mail.replyAllRecipients(own: String): Pair<String, String> {
    val seen = mutableSetOf(own.trim().lowercase())
    fun remaining(values: List<String>): String = values.filter { it.isNotBlank() && seen.add(it.lowercase()) }.joinToString(", ")
    val to = remaining(listOf(address.trim()) + recipientAddresses(recipient))
    val copies = remaining(recipientAddresses(cc))
    return to.ifEmpty { address } to copies
}

/** The bare addresses of a list separated by commas or semicolons, whose entries may be `Name <address>`. */
fun recipientAddresses(value: String): List<String> = recipientContacts(value).map { it.address }

/** Like [recipientAddresses], keeping the names. */
fun recipientContacts(value: String): List<Contact> {
    val entries = mutableListOf(StringBuilder())
    var quoted = false
    var escaped = false
    for (character in value) {
        if (!quoted && (character == ',' || character == ';')) { entries.add(StringBuilder()); continue }
        if (character == '"' && !escaped) quoted = !quoted
        escaped = quoted && character == '\\' && !escaped
        entries.last().append(character)
    }
    return entries.map { entry ->
        val text = entry.trim().toString()
        if (text.endsWith('>') && '<' in text) Contact(
            text.substringBeforeLast('<').trim().removeSurrounding("\"").replace(Regex("\\\\(.)"), "$1"), text.substringAfterLast('<').dropLast(1).trim(),
        ) else Contact("", text)
    }.filter { it.address.isNotEmpty() }
}

fun areValidRecipients(value: String): Boolean = recipientAddresses(value).let { it.isNotEmpty() && it.all(::isValidRecipient) }

fun isValidRecipient(value: String): Boolean = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(value.trim())
