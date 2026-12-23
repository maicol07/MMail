package it.maicol07.mmail.data

import java.util.concurrent.TimeUnit
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject

class GraphClientTest {
    @Test fun listsAttachmentPagesAndDownloadsRawBytesWithImmutableIds() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            val mail = decodeMail(message(), Folder.Inbox, "Body")
            server.enqueue(MockResponse().setBody("""{"value":[{"id":"file/ID=","name":"file.pdf","size":4,"contentType":"application/pdf","contentId":"<logo@id>","@odata.type":"#microsoft.graph.fileAttachment"}],"@odata.nextLink":"${server.url("/v1.0/next")}"}"""))
            server.enqueue(MockResponse().setBody("""{"value":[{"id":"cloud","name":"cloud.docx","size":0,"@odata.type":"#microsoft.graph.referenceAttachment"}]}"""))
            val files = client.loadAttachments(mail)
            assertEquals(2, files.size)
            assertEquals(4L, files.first().size)
            assertTrue(!files.last().downloadable)
            assertEquals(listOf(false, true), files.map { it.cloudLink })
            assertEquals(listOf("logo@id", null), files.map { it.contentId })
            val request = server.takeRequest()
            assertTrue("microsoft.graph.fileAttachment/contentId" in request.requestUrl!!.queryParameter("\$select")!!)
            assertTrue(request.path!!.startsWith("/v1.0/me/messages/immutable%2Fid=/attachments?"))
            assertEquals("IdType=\"ImmutableId\"", request.getHeader("Prefer"))
            server.takeRequest()
            val bytes = byteArrayOf(0, -1, -128, 42)
            server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
            val destination = File.createTempFile("graph-attachment", ".bin").apply { deleteOnExit() }
            client.downloadAttachment(mail, files.first(), destination)
            kotlin.test.assertContentEquals(bytes, destination.readBytes())
            assertEquals("/v1.0/me/messages/immutable%2Fid=/attachments/file%2FID=/\$value", server.takeRequest().path)
            server.enqueue(MockResponse().setBody(okio.Buffer().write(ByteArray(18 * 1024 * 1024))))
            client.downloadAttachment(mail, files.first(), destination)
            assertEquals(18L * 1024 * 1024, destination.length())
        }
    }

    @Test fun resolvesCloudAttachmentsThroughBetaAndAcceptsOnlyHttpsLinks() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            val mail = decodeMail(message(), Folder.Inbox, "Body")
            val file = MailAttachment("cloud/ID=", "cloud.docx", "", downloadable = false, cloudLink = true)
            server.enqueue(MockResponse().setBody("""{"sourceUrl":"https://contoso.sharepoint.com/Shared Documents/cloud.docx?web=1"}"""))
            assertEquals("https://contoso.sharepoint.com/Shared%20Documents/cloud.docx?web=1", client.cloudAttachmentUrl(mail, file))
            assertEquals("/beta/me/messages/immutable%2Fid=/attachments/cloud%2FID=", server.takeRequest().path)
            for (body in listOf("{}", """{"sourceUrl":null}""", """{"sourceUrl":"intent://evil"}""", """{"sourceUrl":"http://contoso.com/file"}""")) {
                server.enqueue(MockResponse().setBody(body))
                assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.cloudAttachmentUrl(mail, file) }.failure)
            }
        }
    }

    @Test fun keepsAtMostFourConcurrentRequestsPerMailbox() = runBlocking {
        MockWebServer().use { server ->
            val active = java.util.concurrent.atomic.AtomicInteger()
            val peak = java.util.concurrent.atomic.AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    Thread.sleep(100)
                    active.decrementAndGet()
                    return MockResponse().setBody("""{"value":[]}""")
                }
            }
            server.start()
            GraphClient({ "token" }, server.url("/v1.0/")).loadMailbox()
            assertEquals(4, peak.get())
        }
    }

    @Test fun rejectsForeignAttachmentPaginationBeforeSendingTokens() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"value":[],"@odata.nextLink":"https://attacker.example/v1.0/next"}"""))
            var tokens = 0
            val client = GraphClient({ tokens++; "token" }, server.url("/v1.0/"))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> {
                client.loadAttachments(decodeMail(message(), Folder.Inbox, "Body"))
            }.failure)
            assertEquals(1, tokens)
        }
    }

    @Test
    fun discoversNestedFoldersAndLoadsTheirMessagesOnDemand() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val standard = Folder.entries.filter { it != Folder.Starred }
            standard.forEachIndexed { index, _ -> server.enqueue(MockResponse().setBody("{\"id\":\"standard-$index\"}")) }
            server.enqueue(MockResponse().setBody("""{"value":[
                {"id":"standard-0","displayName":"Inbox","unreadItemCount":3,"childFolderCount":0},
                {"id":"custom/id=","displayName":"Projects","unreadItemCount":1,"childFolderCount":1}
            ],"@odata.nextLink":"${server.url("/v1.0/folder-page2")}"}"""))
            server.enqueue(MockResponse().setBody("""{"value":[
                {"id":"child","displayName":"Nested","unreadItemCount":0,"childFolderCount":0}
            ]}"""))
            server.enqueue(MockResponse().setBody("{\"value\":[]}"))
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            val folders = client.loadFolders()
            assertEquals(listOf(Folder.Inbox, Folder("custom/id="), Folder("child")), folders.map { it.folder })
            assertEquals(Folder("custom/id="), folders.last().parent)
            assertEquals(3, folders.first().unreadCount)
            assertEquals(9, server.requestCount)
            repeat(standard.size + 1) { server.takeRequest() }
            assertTrue(server.takeRequest().path!!.startsWith("/v1.0/me/mailFolders/custom%2Fid=/childFolders"))
            assertEquals("/v1.0/folder-page2", server.takeRequest().path)
            server.enqueue(page(message()))
            val loaded = client.loadFolder(MailboxState(folders = folders), Folder("custom/id="))
            assertEquals(Folder("custom/id="), loaded.messages.single().folder)
            assertTrue(server.takeRequest().path!!.startsWith("/v1.0/me/mailFolders/custom%2Fid=/messages"))
            assertEquals(loaded, client.loadFolder(loaded, Folder("custom/id=")))
            assertEquals(10, server.requestCount)
        }
    }

    @Test
    fun rejectsForeignFolderPaginationBeforeRequestingTokens() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(6) { server.enqueue(MockResponse().setBody("{\"id\":\"standard-$it\"}")) }
            server.enqueue(MockResponse().setBody("""{"value":[],"@odata.nextLink":"https://attacker.example/v1.0/folders"}"""))
            var tokens = 0
            val client = GraphClient({ tokens++; "test-token" }, server.url("/v1.0/"))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.loadFolders() }.failure)
            assertEquals(7, tokens)
            assertEquals(7, server.requestCount)
        }
    }

    @Test
    fun loadsOwnerAndDirectoryPhotosAndHandlesMissingPermissions() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("photo"))
            assertEquals("photo", client.photo(null)!!.toString(Charsets.UTF_8))
            assertEquals("/v1.0/me/photo/\$value", server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(404))
            assertNull(client.photo("sender@example.com"))
            assertEquals("/v1.0/users/sender@example.com/photo/\$value", server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(403))
            assertNull(client.photo("sender@example.com"))
            server.enqueue(MockResponse().setResponseCode(401))
            assertEquals(MailFailure.Authentication, assertFailsWith<MailProviderException> { client.photo(null) }.failure)
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("unsupported"))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.photo(null) }.failure)
        }
    }

    private fun message(): JSONObject = JSONObject("""{
        "id":"immutable/id=","from":{"emailAddress":{"name":"Sender","address":"sender@example.com"}},
        "toRecipients":[{"emailAddress":{"address":"recipient@example.com"}}],
        "subject":"Subject","bodyPreview":"Preview","body":{"contentType":"text","content":"Full body"},
        "receivedDateTime":"2026-10-24T10:00:00Z","isRead":false,
        "flag":{"flagStatus":"flagged"},"hasAttachments":true,"webLink":"https://outlook.office.com/mail/test","conversationId":"Conversation/ID="
    }""")

    @Test fun readsTheConversation() {
        assertEquals("Conversation/ID=", decodeMail(message(), Folder.Inbox, "").conversationId)
        assertNull(decodeMail(message().put("conversationId", JSONObject.NULL), Folder.Inbox, "").conversationId)
    }

    /** Standard folders load in parallel, so responses are routed by path instead of arrival order. */
    private fun MockWebServer.serveFolders(inbox: MockResponse, extra: Map<String, MockResponse> = emptyMap()) {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path!!.startsWith("/v1.0/me/mailFolders/inbox/")) inbox
                else extra[request.path] ?: MockResponse().setBody("{\"value\":[]}")
        }
    }

    private fun page(message: JSONObject, next: String? = null): MockResponse {
        val json = JSONObject().put("value", org.json.JSONArray().put(message))
        if (next != null) json.put("@odata.nextLink", next)
        return MockResponse().setBody(json.toString())
    }

    @Test fun deltaStartsFromLoadedMessagesThenAppliesChangesAndResyncsWhenExpired() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            val kept = decodeMail(message(), Folder.Inbox, "Opened body")
            val stale = kept.copy(id = "stale", receivedAt = kept.receivedAt!! + 1)
            val elsewhere = kept.copy(id = "archived", folder = Folder.Archive)
            val loaded = MailboxState(listOf(kept, stale, elsewhere), loadedFolders = setOf(Folder.Inbox))
            val deltaLink = server.url("/v1.0/me/mailFolders/inbox/messages/delta?\$deltatoken=1").toString()
            server.enqueue(MockResponse().setBody(JSONObject().put("value", org.json.JSONArray().put(message().put("isRead", true)))
                .put("@odata.nextLink", server.url("/v1.0/me/mailFolders/inbox/messages/delta?\$skiptoken=2").toString()).toString()))
            server.enqueue(MockResponse().setBody(JSONObject().put("value", org.json.JSONArray()).put("@odata.deltaLink", deltaLink).toString()))
            val baseline = client.sync(loaded)
            val first = server.takeRequest()
            assertEquals("/v1.0/me/mailFolders/inbox/messages/delta", first.requestUrl!!.encodedPath)
            assertEquals("receivedDateTime ge 2026-10-24T10:00:00Z", first.requestUrl!!.queryParameter("\$filter"))
            assertTrue(first.getHeader("Prefer")!!.contains("odata.maxpagesize=100"))
            server.takeRequest()
            // The baseline omitted "stale", so it is gone; other folders and opened content are untouched.
            assertEquals(listOf("immutable/id=", "archived"), baseline.messages.map { it.id })
            assertEquals("Opened body", baseline.messages.first().body)
            assertFalse(baseline.messages.first().unread)
            assertEquals(mapOf(Folder.Inbox to deltaLink), baseline.syncCursors)

            server.enqueue(MockResponse().setBody(JSONObject().put("value", org.json.JSONArray()
                .put(JSONObject().put("id", "immutable/id=").put("@removed", JSONObject().put("reason", "deleted")))
                .put(message().put("id", "new"))).put("@odata.deltaLink", "${deltaLink}2").toString()))
            val changed = client.sync(baseline)
            assertEquals(deltaLink, server.takeRequest().requestUrl.toString())
            assertEquals(listOf("archived", "new"), changed.messages.map { it.id })
            assertEquals("${deltaLink}2", changed.syncCursors[Folder.Inbox])

            server.enqueue(MockResponse().setResponseCode(410))
            server.enqueue(page(message().put("id", "fresh"), "next-page"))
            val resynced = client.sync(changed)
            server.takeRequest()
            assertEquals("receivedDateTime desc", server.takeRequest().requestUrl!!.queryParameter("\$orderby"))
            assertEquals(listOf("archived", "fresh"), resynced.messages.map { it.id })
            assertNull(resynced.syncCursors[Folder.Inbox])
            assertEquals("next-page", resynced.nextPages[Folder.Inbox])
        }
    }

    @Test fun deltaReadsFullSummariesForPartialChanges() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            val kept = decodeMail(message(), Folder.Inbox, "Body")
            val gone = kept.copy(id = "gone")
            val deltaLink = server.url("/v1.0/me/mailFolders/inbox/messages/delta?\$deltatoken=1").toString()
            val loaded = MailboxState(listOf(kept, gone), loadedFolders = setOf(Folder.Inbox), syncCursors = mapOf(Folder.Inbox to deltaLink))
            server.enqueue(MockResponse().setBody(JSONObject().put("value", org.json.JSONArray()
                .put(JSONObject().put("id", "immutable/id=").put("isRead", true))
                .put(JSONObject().put("id", "gone").put("isRead", true))).put("@odata.deltaLink", "${deltaLink}2").toString()))
            server.enqueue(MockResponse().setBody(message().put("isRead", true).toString()))
            server.enqueue(MockResponse().setResponseCode(404))
            val synced = client.sync(loaded)
            server.takeRequest()
            assertEquals("/v1.0/me/messages/immutable%2Fid=", server.takeRequest().requestUrl!!.encodedPath)
            assertEquals(listOf("immutable/id="), synced.messages.map { it.id })
            assertFalse(synced.messages.single().unread)
        }
    }

    @Test fun searchesTheFolderWithQuotedKqlAndPagesWithoutChangingFolderCursors() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            server.enqueue(page(message(), server.url("/v1.0/search-next").toString()))
            val existing = MailboxState(nextPages = mapOf(Folder.Inbox to "inbox-next"))
            val first = client.search(existing, Folder.Inbox, "say \"hi\"", null)
            val request = server.takeRequest().requestUrl!!
            assertEquals("/v1.0/me/mailFolders/inbox/messages", request.encodedPath)
            assertEquals("\"say \\\"hi\\\"\"", request.queryParameter("\$search"))
            assertNull(request.queryParameter("\$orderby"))
            assertEquals(ServerSearch(Folder.Inbox, "say \"hi\"", server.url("/v1.0/search-next").toString()), first.search)
            assertEquals(existing.nextPages, first.nextPages)
            assertEquals("immutable/id=", first.messages.single().id)
            server.enqueue(page(message().put("id", "second")))
            val second = client.search(first, Folder.Inbox, "say \"hi\"", first.search!!.next)
            assertEquals("/v1.0/search-next", server.takeRequest().path)
            assertEquals(listOf("immutable/id=", "second"), second.messages.map { it.id })
            assertNull(second.search!!.next)
        }
    }

    @Test
    fun decodesGraphFieldsAndRejectsMalformedResponses() {
        val mail = decodeMail(message(), Folder.Inbox, "Full body")
        assertEquals("immutable/id=", mail.id)
        assertEquals("Full body", mail.body)
        assertEquals("recipient@example.com", mail.recipient)
        assertTrue(mail.unread && mail.starred && mail.hasAttachments)
        assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> {
            decodeMail(message().put("receivedDateTime", "invalid"), Folder.Inbox, "Full body")
        }.failure)
        assertFailsWith<MailProviderException> { decodeMail(message().put("id", ""), Folder.Inbox, "Full body") }
    }

    @Test
    fun defersPaginationAndBodiesUntilRequested() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.serveFolders(page(message(), server.url("/v1.0/page2").toString()), mapOf("/v1.0/page2" to page(message().put("id", "second"))))
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            val mailbox = client.loadMailbox()
            assertEquals(listOf("immutable/id="), mailbox.messages.map { it.id })
            assertEquals("Preview", mailbox.messages.single().body)
            assertTrue(mailbox.hasMore(Folder.Inbox))
            assertEquals(5, server.requestCount)
            val request = (1..5).map { server.takeRequest(1, TimeUnit.SECONDS)!! }.single { it.path!!.startsWith("/v1.0/me/mailFolders/inbox/") }
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            assertTrue(request.getHeader("Prefer")!!.contains("ImmutableId"))
            assertEquals("IdType=\"ImmutableId\"", request.getHeader("Prefer"))
            assertEquals("receivedDateTime desc", request.requestUrl!!.queryParameter("\$orderby"))
            assertTrue("body" !in request.requestUrl!!.queryParameter("\$select")!!.split(","))
            val expanded = client.loadMore(mailbox, Folder.Inbox)
            assertEquals(listOf("immutable/id=", "second"), expanded.messages.map { it.id })
            assertTrue(!expanded.hasMore(Folder.Inbox))
            assertEquals("/v1.0/page2", server.takeRequest().path)
            assertEquals(6, server.requestCount)
            assertEquals(expanded, client.loadMore(expanded, Folder.Inbox))
            assertEquals(6, server.requestCount)
        }
    }

    @Test
    fun loadsFullBodySeparatelyAndValidatesItsFormatAndIdentity() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            val summary = decodeMail(message(), Folder.Inbox, "Preview")
            server.enqueue(MockResponse().setBody(message().toString()))
            val plain = client.loadMessage(summary)
            assertEquals("Full body", plain.body)
            assertNull(plain.htmlBody)
            val request = server.takeRequest()
            assertEquals("/v1.0/me/messages/immutable%2Fid=", request.path)
            assertEquals("IdType=\"ImmutableId\"", request.getHeader("Prefer"))
            val html = "<html><head><title>Hidden title</title><style>p{color:red}</style></head><body><p>Body &amp; café</p><script>secret()</script></body></html>"
            server.enqueue(MockResponse().setBody(message().put("body", JSONObject().put("contentType", "HTML").put("content", html)).toString()))
            val formatted = client.loadMessage(summary)
            assertEquals("Body & café", formatted.body)
            assertEquals(html, formatted.htmlBody)
            assertTrue(MailboxState(listOf(formatted)).messagesIn(Folder.Inbox, "café", MailFilter.All).isNotEmpty())
            assertTrue(MailboxState(listOf(formatted)).messagesIn(Folder.Inbox, "<p>", MailFilter.All).isEmpty())
            server.enqueue(MockResponse().setBody(message().put("body", JSONObject().put("contentType", "rtf").put("content", "unsupported")).toString()))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.loadMessage(summary) }.failure)
            server.enqueue(MockResponse().setBody(message().put("id", "different").toString()))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.loadMessage(summary) }.failure)
        }
    }

    @Test
    fun refusesForeignPaginationLinksBeforeRequestingAnotherToken() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.serveFolders(page(message(), "https://attacker.example/v1.0/messages"))
            var tokens = 0
            val client = GraphClient({ tokens++; "test-token" }, server.url("/v1.0/"))
            val mailbox = client.loadMailbox()
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.loadMore(mailbox, Folder.Inbox) }.failure)
            assertEquals(5, tokens)
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun marksMessagesUnread() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(200))
            GraphClient({ "test-token" }, server.url("/v1.0/")).setRead("id", false)
            assertFalse(JSONObject(server.takeRequest().body.readUtf8()).getBoolean("isRead"))
        }
    }

    @Test
    fun mutationsEncodeIdsAndUseGraphPayloads() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(5) { server.enqueue(MockResponse().setResponseCode(202)) }
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            client.setRead("immutable/id=", true)
            client.setStarred("immutable/id=", true)
            client.move("immutable/id=", Folder.Trash)
            client.send(Draft("recipient@example.com", "Subject", "Body", null))
            client.send(Draft("recipient@example.com", "Re: Subject", "Reply", DraftSource("immutable/id=", DraftKind.Reply)))
            val read = server.takeRequest()
            assertEquals("PATCH", read.method)
            assertEquals("/v1.0/me/messages/immutable%2Fid=", read.path)
            assertTrue(JSONObject(read.body.readUtf8()).getBoolean("isRead"))
            assertEquals("flagged", JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("flag").getString("flagStatus"))
            assertEquals("deleteditems", JSONObject(server.takeRequest().body.readUtf8()).getString("destinationId"))
            val send = server.takeRequest()
            assertEquals("/v1.0/me/sendMail", send.path)
            assertTrue(JSONObject(send.body.readUtf8()).getBoolean("saveToSentItems"))
            assertTrue(server.takeRequest().path!!.endsWith("/reply"))
        }
    }

    @Test
    fun htmlDraftsAreSentAsHtml() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(MockResponse().setResponseCode(202)) }
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            val draft = Draft("recipient@example.com", "Subject", "Body")
            client.send(draft.copy(htmlBody = "<b>Body</b>"))
            client.send(draft)
            val bodies = List(2) { JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("message").getJSONObject("body") }
            assertEquals(listOf("HTML" to "<b>Body</b>", "Text" to "Body"), bodies.map { it.getString("contentType") to it.getString("content") })
        }
    }

    @Test
    fun draftsAreCreatedAsRepliesUpdatedInPlaceAndSentWithoutABody() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("{\"id\":\"draft/id=\"}"))
            server.enqueue(MockResponse().setBody("{\"id\":\"draft/id=\"}"))
            server.enqueue(MockResponse().setBody("{\"id\":\"draft/id=\"}"))
            server.enqueue(MockResponse().setResponseCode(202))
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            assertEquals("draft/id=", client.saveDraft(null, Draft("partial@", "Re: Subject", "Reply", DraftSource("immutable/id=", DraftKind.Reply))))
            assertEquals("draft/id=", client.saveDraft("draft/id=", Draft("", "Re: Subject", "Reply", DraftSource("immutable/id=", DraftKind.Reply))))
            client.sendDraft("draft/id=", Draft("recipient@example.com", "Re: Subject", "Reply", DraftSource("immutable/id=", DraftKind.Reply)))
            val created = server.takeRequest()
            assertEquals("/v1.0/me/messages/immutable%2Fid=/createReply", created.path)
            val message = JSONObject(created.body.readUtf8()).getJSONObject("message")
            assertFalse(message.has("toRecipients"))
            assertEquals("Reply", message.getJSONObject("body").getString("content"))
            val updated = server.takeRequest()
            assertEquals("PATCH", updated.method)
            assertEquals("/v1.0/me/messages/draft%2Fid=", updated.path)
            assertEquals(0, JSONObject(updated.body.readUtf8()).getJSONArray("toRecipients").length())
            assertEquals("PATCH", server.takeRequest().method)
            val send = server.takeRequest()
            assertEquals("POST", send.method)
            assertEquals("/v1.0/me/messages/draft%2Fid=/send", send.path)
            assertEquals(0L, send.bodySize)
            server.enqueue(MockResponse().setResponseCode(204))
            client.deleteDraft("draft/id=")
            val deleted = server.takeRequest()
            assertEquals("DELETE", deleted.method)
            assertEquals("/v1.0/me/messages/draft%2Fid=", deleted.path)
        }
    }

    @Test
    fun replyAllAndForwardReplaceTheRecipientsOfAServerDraftBeforeSending() = runBlocking {
        for ((kind, action) in listOf(DraftKind.ReplyAll to "createReplyAll", DraftKind.Forward to "createForward")) MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(MockResponse().setBody("{\"id\":\"draft\"}")) }
            server.enqueue(MockResponse().setResponseCode(202))
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            client.send(Draft("a@example.com, b@example.com", "Subject", "Body", DraftSource("original", kind), bcc = "hidden@example.com"))
            assertEquals("/v1.0/me/messages/original/$action", server.takeRequest().path)
            val message = JSONObject(server.takeRequest().body.readUtf8())
            fun addresses(field: String) = message.getJSONArray(field).let { list ->
                (0 until list.length()).map { list.getJSONObject(it).getJSONObject("emailAddress").getString("address") }
            }
            assertEquals(listOf("a@example.com", "b@example.com"), addresses("toRecipients"))
            assertEquals(emptyList(), addresses("ccRecipients"))
            assertEquals(listOf("hidden@example.com"), addresses("bccRecipients"))
            assertEquals("/v1.0/me/messages/draft/send", server.takeRequest().path)
        }
    }

    @Test
    fun readableTextKeepsLineBreaks() {
        assertEquals("One two\nThree\nFour\n\nFive", readableText("<p>One\n two</p><p>Three<br>Four</p><div><br></div><div>Five</div>"))
    }

    @Test
    fun retriesInterruptedReadsButNeverInterruptedSends() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            repeat(5) { server.enqueue(MockResponse().setBody("{\"value\":[]}")) }
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            assertTrue(client.loadMailbox().messages.isEmpty())
            assertEquals(6, server.requestCount)

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> {
                client.send(Draft("recipient@example.com", "Subject", "Body", null))
            }.failure)
            assertEquals(7, server.requestCount)
        }
    }

    @Test
    fun stopsAfterThreeInterruptedReads() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            assertEquals(MailFailure.Network, assertFailsWith<MailProviderException> { client.loadFolder(MailboxState(), Folder.Inbox) }.failure)
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun failuresAreSpecificAndSendingIsNeverAutomaticallyRetried() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            for ((status, failure) in listOf(401 to MailFailure.Authentication, 429 to MailFailure.Throttled, 403 to MailFailure.Rejected)) {
                server.enqueue(MockResponse().setResponseCode(status))
                assertEquals(failure, assertFailsWith<MailProviderException> { client.setRead("id", true) }.failure)
            }
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> {
                client.send(Draft("recipient@example.com", "Subject", "Body", null))
            }.failure)
            assertEquals(4, server.requestCount)
            assertFailsWith<IllegalArgumentException> { client.send(Draft("invalid", "Subject", "Body", null)) }
            assertEquals(4, server.requestCount)
        }
    }
}
