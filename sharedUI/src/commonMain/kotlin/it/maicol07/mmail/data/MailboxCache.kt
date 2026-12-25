package it.maicol07.mmail.data

import it.maicol07.mmail.db.Account_folder
import it.maicol07.mmail.db.Account_state
import it.maicol07.mmail.db.Folder_state
import it.maicol07.mmail.db.MailDatabase
import it.maicol07.mmail.db.Message
import it.maicol07.mmail.db.Message_attachment
import it.maicol07.mmail.db.Message_label
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Stored for folders without a server total, so the NOT NULL column needs no migration. */
private const val UNKNOWN_UNREAD = -1

/** Offline copy of each account's [MailboxState]; rows are isolated by provider-qualified account ID. */
class MailboxCache(
    private val database: MailDatabase,
    private val dispatcher: CoroutineDispatcher,
    /** Called with the account ID and mailbox after every save. */
    private val onSaved: (String, MailboxState) -> Unit = { _, _ -> },
) {
    private val queries get() = database.mailboxQueries

    /** Returns the stored mailbox, or null when the account has never been saved. */
    suspend fun load(accountId: String): MailboxState? = withContext(dispatcher) {
        database.transactionWithResult {
            val states = queries.folderStates(accountId).executeAsList()
            val messages = queries.messages(accountId).executeAsList()
            val account = queries.accountState(accountId).executeAsOneOrNull()
            if (states.isEmpty() && messages.isEmpty() && account == null) return@transactionWithResult null
            val labels = queries.labels(accountId).executeAsList().groupBy({ it.message_position }, { Folder(it.folder_id) })
            val attachments = queries.attachments(accountId).executeAsList().groupBy({ it.message_position }) {
                MailAttachment(it.id, it.name, it.content_type, it.downloadable, it.size)
            }
            MailboxState(
                messages = messages.map {
                    Mail(
                        id = it.id, sender = it.sender, address = it.address, subject = it.subject, body = it.body,
                        folder = Folder(it.folder_id), unread = it.unread, starred = it.starred,
                        hasAttachments = it.has_attachments, recipient = it.recipient, webLink = it.web_link,
                        htmlBody = it.html_body, labels = labels[it.position].orEmpty().toSet(),
                        attachments = attachments[it.position].orEmpty(), receivedAt = it.received_at, conversationId = it.conversation_id,
                        opened = it.opened,
                    )
                },
                nextPages = states.mapNotNull { state -> state.next_page?.let { Folder(state.folder_id) to it } }.toMap(),
                folders = queries.folders(accountId).executeAsList().map {
                    AccountFolder(Folder(it.folder_id), it.name, it.parent_id?.let(::Folder), it.unread_count.toInt().takeIf { count -> count != UNKNOWN_UNREAD })
                },
                loadedFolders = states.filter { it.loaded }.mapTo(mutableSetOf()) { Folder(it.folder_id) },
                unavailableFolders = states.filter { it.unavailable }.mapTo(mutableSetOf()) { Folder(it.folder_id) },
                syncCursors = states.mapNotNull { state -> state.sync_cursor?.let { Folder(state.folder_id) to it } }.toMap(),
                mailboxSyncCursor = account?.sync_cursor,
            )
        }
    }

    // ponytail: rewrites the whole account snapshot per save; switch to per-row upserts if large mailboxes make saves slow.
    suspend fun save(accountId: String, mailbox: MailboxState) = withContext(dispatcher) {
        database.transaction { replaceRows(accountId, mailbox) }
        onSaved(accountId, mailbox)
    }

    /** Saves a background change unless the account was signed out meanwhile; returns whether it was saved. */
    suspend fun saveExisting(accountId: String, mailbox: MailboxState): Boolean = withContext(dispatcher) {
        val saved = database.transactionWithResult {
            isCached(accountId).also { if (it) replaceRows(accountId, mailbox) }
        }
        if (saved) onSaved(accountId, mailbox)
        saved
    }

    suspend fun contains(accountId: String): Boolean = withContext(dispatcher) { isCached(accountId) }

    // Every save writes this row.
    private fun isCached(accountId: String) = queries.accountState(accountId).executeAsOneOrNull() != null

    private fun replaceRows(accountId: String, mailbox: MailboxState) {
        deleteRows(accountId)
        mailbox.folders.forEachIndexed { index, folder ->
            queries.insertFolder(Account_folder(accountId, index.toLong(), folder.folder.id, folder.name, folder.parent?.id, (folder.unreadCount ?: UNKNOWN_UNREAD).toLong()))
        }
        (mailbox.nextPages.keys + mailbox.loadedFolders + mailbox.unavailableFolders + mailbox.syncCursors.keys).forEach { folder ->
            queries.insertFolderState(Folder_state(accountId, folder.id, mailbox.nextPages[folder],
                folder in mailbox.loadedFolders, folder in mailbox.unavailableFolders, mailbox.syncCursors[folder]))
        }
        queries.insertAccountState(Account_state(accountId, mailbox.mailboxSyncCursor))
        mailbox.messages.filterNot { it.readOnly }.forEachIndexed { index, mail ->
            val position = index.toLong()
            queries.insertMessage(Message(accountId, position, mail.id, mail.sender, mail.address, mail.subject, mail.body,
                mail.folder.id, mail.unread, mail.starred, mail.hasAttachments, mail.recipient, mail.webLink, mail.htmlBody, mail.receivedAt, mail.conversationId, mail.opened))
            mail.labels.forEach { queries.insertLabel(Message_label(accountId, position, it.id)) }
            mail.attachments.forEachIndexed { attachmentIndex, file ->
                queries.insertAttachment(Message_attachment(accountId, position, attachmentIndex.toLong(),
                    file.id, file.name, file.contentType, file.downloadable, file.size))
            }
        }
    }

    suspend fun delete(accountId: String) = withContext(dispatcher) { database.transaction { deleteRows(accountId) } }

    private fun deleteRows(accountId: String) {
        queries.deleteFolders(accountId)
        queries.deleteFolderStates(accountId)
        queries.deleteAccountState(accountId)
        queries.deleteMessages(accountId)
        queries.deleteLabels(accountId)
        queries.deleteAttachments(accountId)
    }
}
