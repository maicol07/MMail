package it.maicol07.mmail.data

/** Someone the composer can suggest; [name] is blank when unknown. */
data class Contact(val name: String, val address: String)

private const val SUGGESTION_LIMIT = 8

/**
 * Correspondents of the loaded messages, those written to most often first.
 * Search hits count too, but spam and drafts, whose addresses may be incomplete, do not.
 */
fun MailboxState.contacts(): List<Contact> = messages.filter { it.folder != Folder.Junk && it.folder != Folder.Drafts }
    .flatMap { mail ->
        val written = mail.folder == Folder.Sent || Folder.Sent in mail.labels
        (listOf(Contact(mail.sender, mail.address)) + listOf(mail.recipient, mail.cc, mail.bcc).flatMap(::recipientContacts)).map { it to written }
    }
    .filter { (contact) -> isValidRecipient(contact.address) }
    .groupBy { (contact) -> contact.address.trim().lowercase() }.values
    .sortedWith(compareByDescending<List<Pair<Contact, Boolean>>> { uses -> uses.count { it.second } }.thenByDescending { it.size })
    .map { uses ->
        val address = uses.first().first.address.trim()
        Contact(uses.map { it.first.name.trim() }.firstOrNull { it.isNotEmpty() && !it.equals(address, ignoreCase = true) }.orEmpty(), address)
    }

/** Contacts containing every word of [query], those starting with it first. */
fun List<Contact>.matching(query: String): List<Contact> {
    val terms = query.trim().split(Regex("\\s+"))
    return filter { contact -> terms.all { contact.name.contains(it, ignoreCase = true) || contact.address.contains(it, ignoreCase = true) } }
        .sortedByDescending { it.name.startsWith(query.trim(), ignoreCase = true) || it.address.startsWith(query.trim(), ignoreCase = true) }
}

/** Appends [others] without repeating addresses, so suggestions already shown keep their position. */
fun List<Contact>.mergedWith(others: List<Contact>): List<Contact> =
    (this + others).distinctBy { it.address.lowercase() }.take(SUGGESTION_LIMIT)

/** Splits what was typed in a recipient field into completed entries and the text still being edited. */
fun splitRecipients(typed: String): Pair<List<String>, String> {
    val entries = recipientAddresses(typed)
    val ended = typed.lastOrNull()?.let { it.isWhitespace() || it == ',' || it == ';' } == true
    return when {
        ended && areValidRecipients(typed) -> entries to ""
        entries.size > 1 -> entries.dropLast(1) to entries.last()
        else -> emptyList<String>() to typed
    }
}

/** The text after an `@` that starts the word before [cursor], or null when no contact is being mentioned. */
fun mentionQuery(text: String, cursor: Int): String? =
    text.take(cursor).takeLastWhile { !it.isWhitespace() }.trimStart('(').takeIf { it.startsWith('@') }?.drop(1)

/** Completes the mention before [cursor] with [contact]; returns the new text and cursor. */
fun insertMention(text: String, cursor: Int, contact: Contact): Pair<String, Int> {
    val query = mentionQuery(text, cursor) ?: return text to cursor
    val before = text.take(cursor - query.length) + contact.name.ifBlank { contact.address } + " "
    return before + text.drop(cursor) to before.length
}

/** Adds a mentioned [address] to the recipients unless it already receives the message. */
fun Draft.withRecipient(address: String): Draft =
    if (listOf(recipient, cc, bcc).flatMap(::recipientAddresses).any { it.equals(address, ignoreCase = true) }) this
    else copy(recipient = (recipientAddresses(recipient) + address).joinToString(", "))
