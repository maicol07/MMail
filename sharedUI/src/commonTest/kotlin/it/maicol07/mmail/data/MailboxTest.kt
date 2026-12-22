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
        val changed = state.setRead(first.id, true).toggleStar(first.id).move(first.id, Folder.Archive)
        assertFalse(changed.messages.first().unread)
        assertFalse(changed.messages.first().starred)
        assertEquals(first.id, changed.messages.first().id)
        assertEquals(Folder.Archive, changed.messages.first().folder)
        assertEquals(second, changed.messages.last())
        assertFalse(state.move(first.id, Folder.Trash).messagesIn(Folder.Starred, "", MailFilter.All).any { it.id == first.id })
    }

    @Test
    fun swipeActionsAreOfferedOnlyWhereTheyApply() {
        fun offered(mail: Mail, mailbox: MailboxState = state) = SwipeAction.entries.filter { mailbox.canSwipe(it, mail) }
        val toggles = listOf(SwipeAction.ToggleRead, SwipeAction.ToggleStar)
        assertEquals(listOf(SwipeAction.Archive, SwipeAction.Delete) + toggles, offered(first))
        assertEquals(listOf(SwipeAction.Delete) + toggles, offered(first.copy(folder = Folder.Archive)))
        assertEquals(toggles, offered(first.copy(folder = Folder.Trash)))
        assertEquals(listOf(SwipeAction.Delete) + toggles, offered(first, state.copy(unavailableFolders = setOf(Folder.Archive))))
        assertEquals(emptyList(), offered(first.copy(readOnly = true)))
    }

    @Test
    fun listsNewestFirstAcrossFoldersAndKeepsLoadOrderWithoutTimestamps() {
        val older = first.copy(id = "older", receivedAt = 1_000L)
        val newer = first.copy(id = "newer", receivedAt = 2_000L)
        assertEquals(listOf("newer", "older"), MailboxState(listOf(older, newer)).messagesIn(Folder.Inbox, "", MailFilter.All).map { it.id })
        assertEquals(listOf(first.id), state.messagesIn(Folder.Inbox, "", MailFilter.All).map { it.id })
    }

    @Test
    fun replyingToEveryoneSkipsTheOwnAddressAndDuplicates() {
        val mail = first.copy(address = "sender@example.com", recipient = "\"Doe, \\\"J\\\"\" <john@example.com>; ME@example.com", cc = "John@example.com, Copy <copy@example.com>")
        assertEquals("sender@example.com, john@example.com" to "copy@example.com", mail.replyAllRecipients("me@example.com"))
        assertEquals("me@example.com" to "", first.copy(address = "me@example.com", recipient = "me@example.com").replyAllRecipients("me@example.com"))
    }

    @Test
    fun draftsAreSendableOnlyWithValidRecipientsInEveryField() {
        val draft = Draft("a@example.com, B <b@example.com>", "Subject", "Body")
        assertTrue(draft.isSendable)
        assertTrue(draft.copy(bcc = "c@example.com").isSendable)
        assertFalse(draft.copy(bcc = "c@").isSendable)
        assertFalse(draft.copy(recipient = " , ").isSendable)
        assertFalse(draft.copy(body = "").isSendable)
        assertTrue(draft.copy(body = "", source = DraftSource("id", DraftKind.Forward)).isSendable)
    }

    @Test
    fun forwardSubjectAddsPrefixOnce() {
        assertEquals("Fwd: Subject", first.copy(subject = "Subject").forwardSubject())
        assertEquals("FW: Subject", first.copy(subject = "FW: Subject").forwardSubject())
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

    @Test
    fun changesKeepOpenedContentAndRemoveOnlyMatchingMessages() {
        val opened = Mail("a", "S", "s@example.com", "Old", "Full", htmlBody = "<p>Full</p>", unread = true)
        val mailbox = MailboxState(listOf(opened, Mail("b", "S", "s@example.com", "B", "B")))
        val changed = mailbox.withChanges(listOf(opened.copy(subject = "New", body = "Preview", htmlBody = null, unread = false),
            Mail("c", "S", "s@example.com", "C", "C"))) { it.id == "b" }
        assertEquals(listOf("a", "c"), changed.messages.map { it.id })
        assertEquals(Mail("a", "S", "s@example.com", "New", "Full", htmlBody = "<p>Full</p>"), changed.messages.first())
    }

    @Test
    fun newInboxMailIgnoresKnownReadOlderAndOtherFolderMessages() {
        val previous = MailboxState(listOf(Mail("old", "S", "s@example.com", "S", "B", unread = true, receivedAt = 10)))
        val current = previous.copy(messages = previous.messages + listOf(
            Mail("new", "S", "s@example.com", "S", "B", unread = true, receivedAt = 20),
            Mail("label", "S", "s@example.com", "S", "B", Folder.Archive, unread = true, labels = setOf(Folder.Inbox), receivedAt = 30),
            Mail("read", "S", "s@example.com", "S", "B", receivedAt = 40),
            Mail("sent", "S", "s@example.com", "S", "B", Folder.Sent, unread = true, receivedAt = 50),
            Mail("older", "S", "s@example.com", "S", "B", unread = true, receivedAt = 5),
        ))
        assertEquals(listOf("label", "new"), current.newInboxMail(previous).map { it.id })
        assertEquals(setOf("read", "sent"), current.handledIds())
    }

    @Test
    fun withoutFolderDropsOnlyThatFolderAndItsCursors() {
        val mailbox = MailboxState(
            listOf(Mail("draft", "S", "s@example.com", "S", "B", Folder.Drafts), Mail("inbox", "S", "s@example.com", "S", "B")),
            nextPages = mapOf(Folder.Drafts to "p", Folder.Inbox to "q"), loadedFolders = setOf(Folder.Drafts, Folder.Inbox),
            syncCursors = mapOf(Folder.Drafts to "d"),
        ).withoutFolder(Folder.Drafts)
        assertEquals(listOf("inbox"), mailbox.messages.map { it.id })
        assertEquals(setOf(Folder.Inbox), mailbox.loadedFolders)
        assertEquals(setOf(Folder.Inbox), mailbox.nextPages.keys)
        assertTrue(mailbox.syncCursors.isEmpty())
    }
}
