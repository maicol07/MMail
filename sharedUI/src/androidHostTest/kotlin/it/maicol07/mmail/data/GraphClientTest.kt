package it.maicol07.mmail.data

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject

class GraphClientTest {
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
            assertEquals(8, server.requestCount)
            repeat(6) { server.takeRequest() }
            assertTrue(server.takeRequest().path!!.startsWith("/v1.0/me/mailFolders/custom%2Fid=/childFolders"))
            assertEquals("/v1.0/folder-page2", server.takeRequest().path)
            server.enqueue(page(message()))
            val loaded = client.loadFolder(MailboxState(folders = folders), Folder("custom/id="))
            assertEquals(Folder("custom/id="), loaded.messages.single().folder)
            assertTrue(server.takeRequest().path!!.startsWith("/v1.0/me/mailFolders/custom%2Fid=/messages"))
            assertEquals(loaded, client.loadFolder(loaded, Folder("custom/id=")))
            assertEquals(9, server.requestCount)
        }
    }

    @Test
    fun rejectsForeignFolderPaginationBeforeRequestingTokens() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(5) { server.enqueue(MockResponse().setBody("{\"id\":\"standard-$it\"}")) }
            server.enqueue(MockResponse().setBody("""{"value":[],"@odata.nextLink":"https://attacker.example/v1.0/folders"}"""))
            var tokens = 0
            val client = GraphClient({ tokens++; "test-token" }, server.url("/v1.0/"))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.loadFolders() }.failure)
            assertEquals(6, tokens)
            assertEquals(6, server.requestCount)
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
        "flag":{"flagStatus":"flagged"},"hasAttachments":true,"webLink":"https://outlook.office.com/mail/test"
    }""")

    private fun page(message: JSONObject, next: String? = null): MockResponse {
        val json = JSONObject().put("value", org.json.JSONArray().put(message))
        if (next != null) json.put("@odata.nextLink", next)
        return MockResponse().setBody(json.toString())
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
            server.enqueue(page(message(), server.url("/v1.0/page2").toString()))
            repeat(4) { server.enqueue(MockResponse().setBody("{\"value\":[]}")) }
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            val mailbox = client.loadMailbox()
            assertEquals(listOf("immutable/id="), mailbox.messages.map { it.id })
            assertEquals("Preview", mailbox.messages.single().body)
            assertTrue(mailbox.hasMore(Folder.Inbox))
            assertEquals(5, server.requestCount)
            val request = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            assertTrue(request.getHeader("Prefer")!!.contains("ImmutableId"))
            assertEquals("IdType=\"ImmutableId\"", request.getHeader("Prefer"))
            assertEquals("receivedDateTime desc", request.requestUrl!!.queryParameter("\$orderby"))
            assertTrue("body" !in request.requestUrl!!.queryParameter("\$select")!!.split(","))
            repeat(4) { server.takeRequest() }
            server.enqueue(page(message().put("id", "second")))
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
            server.enqueue(page(message(), "https://attacker.example/v1.0/messages"))
            repeat(4) { server.enqueue(MockResponse().setBody("{\"value\":[]}")) }
            var tokens = 0
            val client = GraphClient({ tokens++; "test-token" }, server.url("/v1.0/"))
            val mailbox = client.loadMailbox()
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.loadMore(mailbox, Folder.Inbox) }.failure)
            assertEquals(5, tokens)
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun mutationsEncodeIdsAndUseGraphPayloads() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(5) { server.enqueue(MockResponse().setResponseCode(202)) }
            val client = GraphClient({ "test-token" }, server.url("/v1.0/"))
            client.markRead("immutable/id=")
            client.setStarred("immutable/id=", true)
            client.move("immutable/id=", Folder.Trash)
            client.send("recipient@example.com", "Subject", "Body", null)
            client.send("recipient@example.com", "Re: Subject", "Reply", "immutable/id=")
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
                client.send("recipient@example.com", "Subject", "Body", null)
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
            assertEquals(MailFailure.Network, assertFailsWith<MailProviderException> { client.loadMailbox() }.failure)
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
                assertEquals(failure, assertFailsWith<MailProviderException> { client.markRead("id") }.failure)
            }
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> {
                client.send("recipient@example.com", "Subject", "Body", null)
            }.failure)
            assertEquals(4, server.requestCount)
            assertFailsWith<IllegalArgumentException> { client.send("invalid", "Subject", "Body", null) }
            assertEquals(4, server.requestCount)
        }
    }
}
