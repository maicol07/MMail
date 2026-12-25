package it.maicol07.mmail.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import it.maicol07.mmail.db.MailDatabase
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest

fun testMailboxCache(): MailboxCache =
    MailboxCache(MailDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { MailDatabase.Schema.create(it) }), Dispatchers.Unconfined)

class MailboxCacheTest {
    private val mailbox = MailboxState(
        messages = listOf(
            Mail("ABC", "Sender", "s@example.com", "Subject", "Full body", Folder("Custom/ID"), unread = true, starred = true,
                hasAttachments = true, recipient = "me@example.com", webLink = "https://example.com/m", htmlBody = "<p>Full body</p>",
                labels = setOf(Folder.Inbox, Folder("Label_1")), receivedAt = 1_700_000_000_000, conversationId = "Conversation/ID", opened = true,
                attachments = listOf(MailAttachment("a1", "file.pdf", "application/pdf", size = 42), MailAttachment("a2", "link", "text/uri-list", downloadable = false))),
            Mail("abc", "Other", "o@example.com", "Preview", "Preview"),
        ),
        nextPages = mapOf(Folder.Inbox to "cursor", Folder("Custom/ID") to "cursor-2"),
        folders = listOf(AccountFolder(Folder.Inbox, "Inbox", unreadCount = 3), AccountFolder(Folder("Custom/ID"), "Custom", Folder.Inbox, unreadCount = null)),
        loadedFolders = setOf(Folder.Inbox, Folder("Custom/ID")),
        unavailableFolders = setOf(Folder.Archive),
        syncCursors = mapOf(Folder.Inbox to "delta", Folder.Sent to "sent-delta"),
        mailboxSyncCursor = "history",
    )

    @Test fun roundTripsTheWholeMailboxWithCaseSensitiveIds() = runTest {
        val cache = testMailboxCache()
        cache.save("Outlook:A", mailbox)
        assertEquals(mailbox, cache.load("Outlook:A"))
        assertNull(cache.load("Outlook:a"))
    }

    @Test fun deletingAnAccountKeepsOtherAccounts() = runTest {
        val cache = testMailboxCache()
        cache.save("Outlook:A", mailbox)
        cache.save("Google:B", mailbox)
        cache.delete("Outlook:A")
        assertNull(cache.load("Outlook:A"))
        assertEquals(mailbox, cache.load("Google:B"))
    }

    /** Opens the committed version 1 schema and migrates it; copies without conversations are dropped, so the account loads again. */
    @Test fun migratesTheFirstSchemaToTheCurrentOne() = runTest {
        val file = File.createTempFile("mailbox-v1", ".db").apply { deleteOnExit() }
        File("src/commonMain/sqldelight/databases/1.db").copyTo(file, overwrite = true)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.path}")
        driver.execute(null, """
            INSERT INTO message (account_id, position, id, sender, address, subject, body, folder_id, unread, starred,
                has_attachments, recipient, web_link, html_body, received_at)
            VALUES ('Outlook:A', 0, 'm1', 'Sender', 's@example.com', 'Subject', 'Body', 'inbox', 1, 0, 0, '', '', NULL, 5)
        """.trimIndent(), 0)
        driver.execute(null, "INSERT INTO folder_state (account_id, folder_id, next_page, loaded, unavailable) VALUES ('Outlook:A', 'inbox', 'next', 1, 0)", 0)
        MailDatabase.Schema.migrate(driver, 1, MailDatabase.Schema.version)
        val cache = MailboxCache(MailDatabase(driver), Dispatchers.Unconfined)
        assertNull(cache.load("Outlook:A"))
        cache.save("Outlook:A", mailbox)
        assertEquals(mailbox, cache.load("Outlook:A"))
        driver.close()
    }

    @Test fun aBackgroundSaveDoesNotBringBackASignedOutAccount() = runTest {
        val cache = testMailboxCache()
        cache.save("Outlook:A", MailboxState())
        assertTrue(cache.saveExisting("Outlook:A", mailbox))
        assertEquals(mailbox, cache.load("Outlook:A"))
        cache.delete("Outlook:A")
        assertFalse(cache.saveExisting("Outlook:A", mailbox))
        assertFalse(cache.contains("Outlook:A"))
        assertNull(cache.load("Outlook:A"))
    }
}
