package it.maicol07.mmail.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MailboxTest {
    @Test
    fun nestedFolderPathsDistinguishFoldersWithTheSameNameAndKeepIdsCaseSensitive() {
        val root = Folder("Projects")
        val child = Folder("child")
        val other = Folder("Child")
        val folders = listOf(AccountFolder(root, "Projects"), AccountFolder(child, "Invoices", root), AccountFolder(other, "Invoices"))
        assertEquals("Projects / Invoices", folderPath(child, folders))
        assertEquals("Invoices", folderPath(other, folders))
        assertEquals("", folderPath(Folder("unknown"), folders))
        val message = Mail("id", "Sender", "sender@example.com", "Subject", "Body", folder = child)
        assertTrue(MailboxState(listOf(message)).messagesIn(other, "", MailFilter.All).isEmpty())
    }

    private val first = Mail("immutable/1=", "Sender", "sender@example.com", "Subject", "Body", unread = true, starred = true, hasAttachments = true)
    private val second = first.copy(id = "immutable/2=", folder = Folder.Sent, recipient = "recipient@example.com", unread = false)
    private val state = MailboxState(listOf(first, second))

    @Test
    fun virtualStarredPaginationExcludesTrash() {
        val trashOnly = state.copy(nextPages = mapOf(Folder.Trash to "trash-page"))
        assertFalse(trashOnly.hasMore(Folder.Starred))
        assertTrue(trashOnly.hasMore(Folder.Trash))
        val inbox = trashOnly.copy(nextPages = trashOnly.nextPages + (Folder.Inbox to "inbox-page"))
        assertTrue(inbox.hasMore(Folder.Starred))
        assertTrue(inbox.hasMore(Folder.Inbox))
        assertFalse(inbox.hasMore(Folder.Archive))
    }

    @Test
    fun productionMailboxStartsEmpty() {
        assertTrue(MailboxState().messages.isEmpty())
    }

    @Test
    fun searchCombinesFolderQueryAndFilter() {
        assertEquals(listOf(first), state.messagesIn(Folder.Inbox, "  SENDER  ", MailFilter.Attachments))
        assertTrue(state.messagesIn(Folder.Inbox, "nonexistent", MailFilter.All).isEmpty())
        assertEquals(listOf(first), state.messagesIn(Folder.Inbox, "", MailFilter.Unread))
        assertEquals(listOf(second), state.messagesIn(Folder.Sent, "recipient@example.com", MailFilter.All))
    }

    @Test
    fun readingStarringAndMovingPreserveOtherMessagesAndGraphIds() {
        val changed = state.markRead(first.id).toggleStar(first.id).move(first.id, Folder.Archive)
        assertFalse(changed.messages.first().unread)
        assertFalse(changed.messages.first().starred)
        assertEquals(first.id, changed.messages.first().id)
        assertEquals(Folder.Archive, changed.messages.first().folder)
        assertEquals(second, changed.messages.last())
        assertFalse(state.move(first.id, Folder.Trash).messagesIn(Folder.Starred, "", MailFilter.All).any { it.id == first.id })
    }

    @Test
    fun listsNewestFirstAcrossFoldersAndKeepsLoadOrderWithoutTimestamps() {
        val older = first.copy(id = "older", receivedAt = 1_000L)
        val newer = first.copy(id = "newer", receivedAt = 2_000L)
        assertEquals(listOf("newer", "older"), MailboxState(listOf(older, newer)).messagesIn(Folder.Inbox, "", MailFilter.All).map { it.id })
        assertEquals(listOf(first.id), state.messagesIn(Folder.Inbox, "", MailFilter.All).map { it.id })
    }

    @Test
    fun replySubjectAddsPrefixOnce() {
        assertEquals("Re: Subject", first.replySubject())
        assertEquals("RE: Subject", first.copy(subject = "RE: Subject").replySubject())
    }

    @Test
    fun recipientValidationRejectsMalformedAddresses() {
        assertTrue(isValidRecipient("  recipient@example.com  "))
        assertFalse(isValidRecipient("address"))
        assertFalse(isValidRecipient("a@example.com,b@example.com"))
        assertFalse(isValidRecipient("a b@example.com"))
    }
}
