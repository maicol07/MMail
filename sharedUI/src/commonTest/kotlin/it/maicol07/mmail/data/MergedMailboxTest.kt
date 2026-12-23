package it.maicol07.mmail.data

import kotlin.test.*

class MergedMailboxTest {
    private fun mail(id: String, at: Long?, folder: Folder = Folder.Inbox, starred: Boolean = false) =
        Mail(id, "Sender", "sender@example.com", "Subject", "Body", folder = folder, starred = starred, receivedAt = at)
    private fun mailbox(vararg mails: Mail, more: Boolean = false) =
        MailboxState(mails.toList(), nextPages = if (more) mapOf(Folder.Inbox to "next") else emptyMap(), loadedFolders = setOf(Folder.Inbox))
    private fun MergedMailbox.inbox(query: String = "") = messagesIn(Folder.Inbox, query, MailFilter.All).map { it.accountId to it.mail.id }

    @Test fun mergesNewestFirstAndKeepsCollidingIdsApart() {
        val merged = MergedMailbox(mapOf("a" to mailbox(mail("1", 10), mail("2", 30)), "b" to mailbox(mail("1", 20))), emptySet())
        assertEquals(listOf("a" to "2", "b" to "1", "a" to "1"), merged.inbox())
        assertEquals(20, merged.find(messageKey("b", "1"))?.mail?.receivedAt)
        assertNull(merged.find(messageKey("b", "2")))
    }

    @Test fun pagingNeverInsertsAboveTheMessagesAlreadyListed() {
        val b = mailbox(mail("b1", 45), mail("b2", 5), mail("unknown", null))
        val before = MergedMailbox(mapOf("a" to mailbox(mail("a1", 50), mail("a2", 40), more = true), "b" to b), emptySet()).inbox()
        val after = MergedMailbox(mapOf("a" to mailbox(mail("a1", 50), mail("a2", 40), mail("a3", 30)), "b" to b), emptySet()).inbox()
        assertEquals(listOf("a1", "b1", "a2"), before.map { it.second })
        assertEquals(before, after.take(before.size))
        assertEquals(listOf("a3", "b2", "unknown"), after.drop(before.size).map { it.second })
    }

    @Test fun aStalledAccountNeitherPagesNorHoldsBackTheOthers() {
        val mailboxes = mapOf("a" to mailbox(mail("a1", 50), more = true), "b" to mailbox(mail("b1", 5), more = true))
        assertEquals(listOf("a" to "a1"), MergedMailbox(mailboxes, emptySet()).inbox())
        val stalled = MergedMailbox(mailboxes, setOf("a"))
        assertEquals(listOf("a" to "a1", "b" to "b1"), stalled.inbox())
        assertEquals(listOf("b"), stalled.withMore(Folder.Inbox, ""))
    }

    @Test fun aSubmittedSearchPagesOnlyTheAccountsWithMoreHits() {
        val found = mailbox(mail("a1", 50), more = true).withSearchResults(Folder.Inbox, "Subject", listOf(mail("hit", 1)), "2")
        val merged = MergedMailbox(mapOf("a" to found, "b" to mailbox(mail("b1", 5), more = true)), emptySet())
        assertEquals(listOf("a"), merged.withMore(Folder.Inbox, "Subject"))
        assertEquals(listOf("a1", "b1", "hit"), merged.inbox("Subject").map { it.second })
    }

    @Test fun summaryAddsUnreadCountsAndHidesOnlyFoldersMissingEverywhere() {
        val a = MailboxState(folders = listOf(AccountFolder(Folder.Inbox, "Inbox", unreadCount = 3), AccountFolder(Folder("custom"), "Custom")),
            unavailableFolders = setOf(Folder.Archive, Folder.Junk))
        val b = MailboxState(folders = listOf(AccountFolder(Folder.Inbox, "Inbox", unreadCount = 4)), unavailableFolders = setOf(Folder.Junk))
        val summary = MergedMailbox(mapOf("a" to a, "b" to b), emptySet()).folderSummary()
        assertEquals(7, summary.unreadIn(Folder.Inbox))
        assertEquals(setOf(Folder.Junk), summary.unavailableFolders)
        assertTrue(summary.folders.none { it.folder == Folder("custom") })
    }
}
