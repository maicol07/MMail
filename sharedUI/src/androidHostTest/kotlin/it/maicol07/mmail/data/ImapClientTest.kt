package it.maicol07.mmail.data

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyStore
import java.util.Base64
import java.util.Collections
import java.util.Properties
import javax.mail.Session
import javax.mail.internet.MimeMessage
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import kotlin.test.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

private const val PASSWORD = "changeit"

/** A certificate valid only for the name `localhost`, trusted only by [context]. */
private object TestCertificate {
    val file: File = File(Files.createTempDirectory("imap-tls").toFile(), "server.p12").also { file ->
        file.parentFile.deleteOnExit()
        file.deleteOnExit()
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "test", "-keyalg", "EC", "-dname", "CN=localhost",
            "-ext", "SAN=dns:localhost", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASSWORD, "-validity", "2",
        ).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor() == 0) { output }
    }
    val context: SSLContext = SSLContext.getInstance("TLS").apply {
        val keys = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }
        init(
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, PASSWORD.toCharArray()) }.keyManagers,
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }.trustManagers, null,
        )
    }
}

private fun credentials(imap: Int, smtp: Int = imap, host: String = "localhost", security: MailSecurity = MailSecurity.Tls, password: String = "secret") =
    ImapCredentials("me@example.com", "me", password, MailServer(host, imap, security), MailServer(host, smtp, security))

private fun failureOf(block: suspend () -> Unit): MailFailure = assertFailsWith<MailProviderException> { runBlocking { block() } }.failure

class ImapClientTest {
    private val directory: File = Files.createTempDirectory("imap").toFile()
    private lateinit var server: GreenMail
    private lateinit var client: ImapClient

    @BeforeTest fun start() {
        System.setProperty("greenmail.tls.keystore.file", TestCertificate.file.path)
        System.setProperty("greenmail.tls.keystore.password", PASSWORD)
        server = GreenMail(arrayOf("imaps", "smtps", "imap", "smtp").map { ServerSetup(0, "localhost", it) }.toTypedArray())
        server.start()
        server.setUser("me@example.com", "me", "secret")
        client = newClient()
    }

    @AfterTest fun stop() {
        runBlocking { client.close() }
        server.stop()
        directory.deleteRecursively()
    }

    private fun newClient(host: String = "localhost", password: String = "secret") =
        ImapClient(credentials(server.imaps.port, server.smtps.port, host, password = password), TestCertificate.context.socketFactory)

    private fun deliver(subject: String, content: String = "Content-Type: text/plain; charset=utf-8\r\n\r\nHello", id: String = subject) {
        val raw = "From: =?UTF-8?Q?Citt=C3=A0?= <from@example.com>\r\nTo: Me <me@example.com>\r\nCc: other@example.com\r\n" +
            "Message-ID: <$id@example.com>\r\nSubject: $subject\r\nMIME-Version: 1.0\r\n$content"
        server.userManager.getUser("me").deliver(MimeMessage(Session.getInstance(Properties()), raw.toByteArray().inputStream()))
    }

    private fun createFolders(vararg names: String) = names.forEach { server.managers.imapHostManager.createMailbox(server.userManager.getUser("me"), it) }
    private fun staged(vararg files: OutgoingFile) = StagedAttachments(directory, files.toList())
    private fun MailboxState.subjects(folder: Folder) = messages.filter { it.folder == folder }.map { it.subject }.toSet()

    private val attachmentMessage = "Content-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\nContent-Type: multipart/alternative; boundary=a\r\n\r\n" +
        "--a\r\nContent-Type: text/plain; charset=nonsense\r\n\r\nPlain\r\n--a\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<b>Città</b>\r\n--a--\r\n" +
        "--b\r\nContent-Type: application/pdf; name=\"a.pdf\"\r\nContent-Disposition: attachment; filename=\"a.pdf\"\r\n" +
        "Content-Transfer-Encoding: base64\r\nContent-ID: <c1>\r\n\r\nAAECAw==\r\n--b--\r\n"

    @Test fun rejectsServersWithoutTlsAndCertificatesThatDoNotMatch() {
        val trusted = TestCertificate.context.socketFactory
        // GreenMail does not offer STARTTLS on its plaintext ports.
        val plain = ImapClient(credentials(server.imap.port, server.smtp.port, security = MailSecurity.StartTls), trusted)
        assertEquals(MailFailure.InsecureConnection, failureOf { plain.loadFolders() })
        assertEquals(MailFailure.InsecureConnection, failureOf { plain.verifySending() })
        assertEquals(MailFailure.InsecureConnection, failureOf { ImapClient(credentials(server.imap.port), trusted).loadFolders() })
        // Trusted certificate, wrong host name.
        assertEquals(MailFailure.InsecureConnection, failureOf { newClient(host = "127.0.0.1").loadFolders() })
        assertEquals(MailFailure.InsecureConnection, failureOf { newClient(host = "127.0.0.1").verifySending() })
        val untrusting = ImapClient(credentials(server.imaps.port, server.smtps.port))
        assertEquals(MailFailure.InsecureConnection, failureOf { untrusting.loadFolders() })
        assertEquals(MailFailure.InsecureConnection, failureOf { untrusting.verifySending() })
        assertEquals(MailFailure.Authentication, failureOf { newClient(password = "wrong").loadFolders() })
        assertEquals(MailFailure.Authentication, failureOf { newClient(password = "wrong").verifySending() })
    }

    @Test fun mapsFoldersAndReadsMessages() = runBlocking {
        createFolders("Trash", "Work", "Work.Invoices")
        deliver("Report", attachmentMessage)
        val state = client.loadMailbox()
        assertEquals(setOf(Folder.Inbox, Folder.Trash, Folder("imap:Work"), Folder("imap:Work.Invoices")), state.folders.map { it.folder }.toSet())
        assertEquals(Folder("imap:Work"), state.folders.single { it.name == "Invoices" }.parent)
        assertTrue(Folder.Archive in state.unavailableFolders)
        val summary = state.messages.single()
        assertEquals(listOf("Città", "from@example.com", "Report"), listOf(summary.sender, summary.address, summary.subject))
        assertTrue(summary.unread && summary.hasAttachments)
        val full = client.loadMessage(summary)
        assertEquals("Plain", full.body.trim())
        assertEquals("<b>Città</b>", full.htmlBody?.trim())
        assertEquals("other@example.com", full.cc)
        // Reading must not mark the message as read.
        assertTrue(client.loadMessage(summary).unread)
        val attachment = client.loadAttachments(full).single()
        assertEquals(listOf("a.pdf", "application/pdf", "c1"), listOf(attachment.name, attachment.contentType, attachment.contentId))
        val file = File(directory, "a.pdf")
        client.downloadAttachment(full, attachment, file)
        assertContentEquals(byteArrayOf(0, 1, 2, 3), file.readBytes())
    }

    @Test fun pagesAndSearches() = runBlocking {
        repeat(230) { deliver("m$it") }
        val first = client.loadMailbox()
        assertEquals((130..229).map { "m$it" }.toSet(), first.subjects(Folder.Inbox))
        // Mail arriving between pages must not shift them.
        deliver("m-late")
        val second = client.loadMore(first, Folder.Inbox)
        assertEquals((30..229).map { "m$it" }.toSet(), second.subjects(Folder.Inbox))
        val hits = client.search(first, Folder.Inbox, "m", null)
        assertEquals(50, client.search(MailboxState(), Folder.Inbox, "m", null).messages.size)
        val all = generateSequence(hits) { state -> state.search?.next?.let { runBlocking { client.search(state, Folder.Inbox, "m", it) } } }.last()
        assertEquals(231, all.messages.size)
        val third = client.loadMore(second, Folder.Inbox)
        assertEquals(230, third.messages.size)
        assertFalse(third.hasMore(Folder.Inbox))
        assertEquals(231, client.sync(third).messages.size)
    }

    @Test fun syncFindsNewChangedAndDeletedMessages() = runBlocking {
        createFolders("Trash")
        listOf("a", "b", "c").forEach { deliver(it) }
        val before = client.loadMailbox()
        fun id(subject: String) = before.messages.single { it.subject == subject }.id
        val other = newClient()
        other.setRead(id("a"), true)
        other.setStarred(id("a"), true)
        other.move(id("b"), Folder.Trash)
        // Servers store arrival times in whole seconds, and only newer mail is announced.
        Thread.sleep(1100)
        deliver("d")
        // A new client has nothing in memory, like after a restart.
        val after = newClient().sync(before)
        assertEquals(setOf("a", "c", "d"), after.subjects(Folder.Inbox))
        val changed = after.messages.single { it.subject == "a" }
        assertTrue(!changed.unread && changed.starred && changed.id == id("a"))
        assertEquals(listOf("d"), after.newInboxMail(before).map { it.subject })
        other.close()
    }

    @Test fun reloadsTheFolderWhenUidValidityChanges() = runBlocking {
        deliver("a")
        val state = client.loadMailbox()
        val (folder, validity, uid) = state.messages.single().id.split(':')
        val stale = state.copy(
            messages = state.messages.map { it.copy(id = "$folder:${validity.toLong() + 1}:$uid", subject = "stale") },
            syncCursors = mapOf(Folder.Inbox to "${validity.toLong() + 1}:-1:1"),
        )
        assertEquals(state.messages.map { it.id to "a" }, client.sync(stale).messages.map { it.id to it.subject })
        assertEquals(MailFailure.Rejected, failureOf { client.setRead(stale.messages.single().id, true) })
    }

    @Test fun movedMessagesKeepTheirIdUntilRestart() = runBlocking {
        createFolders("Trash")
        deliver("a")
        var state = client.loadFolder(client.loadMailbox(), Folder.Trash)
        val id = state.messages.single().id
        client.move(id, Folder.Trash)
        state = client.sync(state.move(id, Folder.Trash))
        assertEquals(listOf(id to Folder.Trash), state.messages.map { it.id to it.folder })
        // Another session only knows the ID, which still names the old folder.
        assertEquals(listOf("a" to Folder.Trash), newClient().sync(state).messages.map { it.subject to it.folder })
        client.move(id, Folder.Inbox)
        assertEquals(listOf(id to Folder.Inbox), client.sync(state.move(id, Folder.Inbox)).messages.map { it.id to it.folder })
    }

    @Test fun repliesStayInTheConversationOfTheFirstMessage() = runBlocking {
        deliver("First", id = "root")
        deliver("Second", "References: <root@example.com>\r\n <middle@example.com>\r\nIn-Reply-To: <middle@example.com>\r\nContent-Type: text/plain\r\n\r\nHello")
        deliver("Other")
        val messages = client.loadMailbox().messages.associateBy { it.subject }
        assertEquals("<root@example.com>", messages.getValue("First").conversationId)
        assertEquals("<root@example.com>", messages.getValue("Second").conversationId)
        assertEquals("<Other@example.com>", messages.getValue("Other").conversationId)
        val reply = Draft("to@example.com", "Re: Second", "Answer", DraftSource(messages.getValue("Second").id, DraftKind.Reply))
        // A draft reopened without its source keeps the thread too.
        val draft = client.saveDraft(null, reply)
        assertTrue(client.send(draft, reply.copy(source = null), staged()))
        val sent = client.loadFolder(client.loadMailbox(), Folder.Sent).messages.single { it.folder == Folder.Sent }
        assertEquals("<root@example.com>", sent.conversationId)
        assertEquals("<Second@example.com>", server.receivedMessages.first { it.subject == "Re: Second" }.getHeader("In-Reply-To").single())
    }

    @Test fun draftsAreReplacedAndSentOnceWithACopyInSent() = runBlocking {
        deliver("Question", id = "original")
        val source = client.loadMailbox().messages.single()
        val draft = Draft("to@example.com", "Re: Question", "Answer", DraftSource(source.id, DraftKind.Reply), bcc = "hidden@example.com")
        val first = client.saveDraft(null, draft.copy(recipient = "incomplete"))
        assertEquals("incomplete", client.loadMessage(Mail(first, "", "", "", "", Folder.Drafts)).recipient)
        // Resuming loses the source, but not the thread.
        val second = client.saveDraft(first, draft.copy(source = null))
        val drafts = client.loadFolder(client.sync(MailboxState()), Folder.Drafts)
        assertEquals(listOf(second), drafts.messages.filter { it.folder == Folder.Drafts }.map { it.id })
        assertTrue(client.send(second, draft.copy(source = null), staged(OutgoingFile("n.txt", "text/plain", File(directory, "n").apply { writeText("note") }))))
        // One copy per recipient, Bcc included.
        assertEquals(2, server.receivedMessages.count { it.subject == "Re: Question" && it.getHeader("Bcc") == null && it.getHeader("In-Reply-To")[0] == "<original@example.com>" })
        val state = client.loadFolder(client.loadFolder(client.loadMailbox(), Folder.Sent), Folder.Drafts)
        assertEquals(emptySet(), state.subjects(Folder.Drafts))
        val sent = state.messages.single { it.folder == Folder.Sent }
        assertTrue(!sent.unread && sent.hasAttachments)
        assertEquals(listOf("n.txt"), client.loadAttachments(sent).map { it.name })
    }

    @Test fun forwardsTheOriginalAttachments() = runBlocking {
        deliver("Report", attachmentMessage)
        val source = client.loadMailbox().messages.single()
        client.send(null, Draft("to@example.com", "Fwd: Report", "", DraftSource(source.id, DraftKind.Forward), htmlBody = "<p>See</p>"), staged())
        val sent = client.loadFolder(client.loadMailbox(), Folder.Sent).messages.single { it.folder == Folder.Sent }
        val file = File(directory, "copy")
        client.downloadAttachment(sent, client.loadAttachments(sent).single(), file)
        assertContentEquals(byteArrayOf(0, 1, 2, 3), file.readBytes())
    }

    @Test fun idleReportsNewMailAndStopsWhenCancelled() = runBlocking {
        val changes = Channel<Unit>(Channel.UNLIMITED)
        val watching = launch { client.watchInbox { changes.send(Unit) } }
        withTimeout(20_000) {
            changes.receive()
            // GreenMail does not report a message delivered just before IDLE starts, so another one follows.
            do { deliver("a") } while (withTimeoutOrNull(2_000) { changes.receive() } == null)
            watching.cancel()
            watching.join()
        }
    }
}

/** Answers IMAP commands from [answers], keyed by a prefix of the command, to exercise extensions GreenMail lacks. */
private class ScriptedImap(private val capabilities: String, private val answers: List<Pair<String, List<String>>>) : AutoCloseable {
    val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val socket: ServerSocket = TestCertificate.context.serverSocketFactory.createServerSocket(0)
    val port: Int get() = socket.localPort

    init {
        thread(isDaemon = true) {
            try {
                socket.accept().use { peer ->
                    val output = peer.outputStream
                    fun line(value: String) = output.write("$value\r\n".toByteArray())
                    line("* OK [CAPABILITY IMAP4rev1 $capabilities] ready")
                    for (request in peer.inputStream.bufferedReader().lineSequence()) {
                        val tag = request.substringBefore(' ')
                        val command = request.substringAfter(' ')
                        commands.add(command)
                        if (command == "CAPABILITY") line("* CAPABILITY IMAP4rev1 $capabilities")
                        answers.find { command.startsWith(it.first) }?.second?.forEach(::line)
                        line("$tag OK done")
                        if (command == "LOGOUT") break
                    }
                }
            } catch (_: java.io.IOException) { /* The test ended. */ }
        }
    }

    override fun close() = socket.close()
}

class ImapExtensionsTest {
    private fun id(uid: Int) = Base64.getUrlEncoder().withoutPadding().encodeToString("INBOX".toByteArray()) + ":7:$uid"
    private fun mail(uid: Int) = Mail(id(uid), "S", "s@example.com", "m$uid", "opened", unread = true)
    private val list = "LIST" to listOf("* LIST (\\HasNoChildren) \"/\" INBOX", "* LIST (\\HasNoChildren \\Trash) \"/\" Bin", "* LIST (\\Noselect) \"/\" Shared")
    private fun select(modSeq: Int, messages: Int) = "EXAMINE" to listOf("* $messages EXISTS", "* OK [UIDVALIDITY 7] ok", "* OK [UIDNEXT 9] ok", "* OK [HIGHESTMODSEQ $modSeq] ok")

    private fun sync(server: ScriptedImap): MailboxState = runBlocking {
        val state = MailboxState((1..3).map(::mail), loadedFolders = setOf(Folder.Inbox), syncCursors = mapOf(Folder.Inbox to "7:10:1"))
        val client = ImapClient(credentials(server.port), TestCertificate.context.socketFactory)
        client.sync(state).also { client.close() }
    }

    @Test fun condstoreReadsOnlyChangedFlagsAndStillFindsDeletions() {
        ScriptedImap("CONDSTORE ENABLE", listOf(
            list, select(12, 2), "UID FETCH 1:* (UID)" to listOf("* 1 FETCH (UID 1)", "* 2 FETCH (UID 3)"),
            "UID FETCH 1:* (FLAGS) (CHANGEDSINCE 10)" to listOf("* 2 FETCH (UID 3 MODSEQ (12) FLAGS (\\Seen \\Flagged))"),
            "FETCH 2 (FLAGS)" to listOf("* 2 FETCH (FLAGS (\\Seen \\Flagged))"),
        )).use { server ->
            val state = sync(server)
            assertEquals(listOf(id(1), id(3)), state.messages.map { it.id })
            assertEquals(listOf(true to false, false to true), state.messages.map { it.unread to it.starred })
            assertEquals("7:12:1", state.syncCursors[Folder.Inbox])
            assertEquals(setOf(Folder.Inbox, Folder.Trash), state.folders.map { it.folder }.toSet())
            assertTrue(server.commands.any { "CHANGEDSINCE 10" in it }, server.commands.toString())
        }
    }

    @Test fun unchangedModseqSkipsFlags() {
        ScriptedImap("CONDSTORE ENABLE", listOf(
            list, select(10, 3), "UID FETCH 1:* (UID)" to (1..3).map { "* $it FETCH (UID $it)" },
        )).use { server ->
            assertEquals(3, sync(server).messages.size)
            assertTrue(server.commands.none { "FLAGS" in it }, server.commands.toString())
        }
    }

    @Test fun refusesToMoveWithoutMoveOrUidplus() {
        ScriptedImap("", listOf(
            list, "SELECT" to listOf("* 1 EXISTS", "* OK [UIDVALIDITY 7] ok", "* OK [READ-WRITE] ok"),
            "UID FETCH 1 " to listOf("* 1 FETCH (UID 1)"),
            "FETCH 1 " to listOf("* 1 FETCH (BODY[HEADER.FIELDS (MESSAGE-ID)] \"\")"),
        )).use { server ->
            val client = ImapClient(credentials(server.port), TestCertificate.context.socketFactory)
            assertEquals(MailFailure.Rejected, failureOf { client.move(id(1), Folder.Trash) })
            runBlocking { client.close() }
            assertTrue(server.commands.none { it.startsWith("COPY") || it.startsWith("STORE") || it.startsWith("EXPUNGE") }, server.commands.toString())
            // CLOSE expunges unless the folder was reopened read-only.
            server.commands.zipWithNext().filter { it.second == "CLOSE" }.forEach { assertEquals("EXAMINE INBOX", it.first) }
        }
    }
}
