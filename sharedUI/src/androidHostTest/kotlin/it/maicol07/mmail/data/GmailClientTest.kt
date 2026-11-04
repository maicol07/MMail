package it.maicol07.mmail.data

import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject

class GmailClientTest {
    private fun message(): JSONObject = JSONObject("""{
      "id":"Opaque/ID=","threadId":"thread","internalDate":"1700000000000",
      "labelIds":["INBOX","UNREAD","STARRED","Label_Project"],"snippet":"Preview",
      "payload":{"mimeType":"multipart/mixed","body":{},"headers":[
        {"name":"From","value":"Alice <alice@example.com>"},{"name":"To","value":"me@example.com"},
        {"name":"Subject","value":"Subject"}],"parts":[
          {"mimeType":"text/plain","body":{"data":"SGVsbG8"}},
          {"mimeType":"text/html","body":{"data":"PGI-SGVsbG88L2I-"}},
          {"mimeType":"application/pdf","filename":"file.pdf","body":{"attachmentId":"file"}}]}}
    """)

    @Test fun preservesLabelsAndDecodesMultipartMessages() {
        val mail = GmailClient({ "token" }, { "me@example.com" }).decode(message())
        assertEquals("Opaque/ID=", mail.id)
        assertEquals("alice@example.com", mail.address)
        assertEquals("Hello", mail.body)
        assertEquals("<b>Hello</b>", mail.htmlBody)
        assertTrue(mail.hasAttachments)
        assertTrue(mail.unread)
        assertTrue(mail.starred)
        val state = MailboxState(listOf(mail))
        assertEquals(listOf(mail), state.messagesIn(Folder("Label_Project"), "", MailFilter.All))
        assertEquals(listOf(mail), state.messagesIn(Folder.Inbox, "", MailFilter.All))
        val trashed = state.move(mail.id, Folder.Trash)
        assertTrue(trashed.messagesIn(Folder("Label_Project"), "", MailFilter.All).isEmpty())
        val sent = GmailClient({ "token" }, { "me@example.com" }).decode(message().put("labelIds", org.json.JSONArray(listOf("SENT"))))
        assertEquals(listOf(sent), MailboxState(listOf(sent)).messagesIn(Folder.Archive, "", MailFilter.All))
    }

    @Test fun usesOpaquePageTokensAndEscapesMessageIds() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            server.enqueue(MockResponse().setBody("""{"messages":[{"id":"Opaque/ID="}]}"""))
            server.enqueue(MockResponse().setBody(message().toString()))
            val state = client.loadMore(MailboxState(nextPages = mapOf(Folder.Inbox to "opaque+/=")), Folder.Inbox)
            assertEquals("opaque+/=", server.takeRequest().requestUrl!!.queryParameter("pageToken"))
            assertEquals("/gmail/messages/Opaque%2FID=?format=full", server.takeRequest().path)
            assertFalse(state.hasMore(Folder.Inbox))
            assertEquals(1, state.messages.size)
        }
    }

    @Test fun modifiesLabelsAndDoesNotRetryAnUncertainSend() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            server.enqueue(MockResponse().setBody("{}"))
            client.move("ID", Folder.Trash)
            val mutation = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("TRASH", mutation.getJSONArray("addLabelIds").getString(0))
            assertEquals(listOf("INBOX", "SPAM"), mutation.getJSONArray("removeLabelIds").let { listOf(it.getString(0), it.getString(1)) })
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> { client.send("to@example.com", "Subject", "Body", null) }.failure)
            val sent = JSONObject(server.takeRequest().body.readUtf8())
            val mime = Base64.getUrlDecoder().decode(sent.getString("raw")).toString(Charsets.UTF_8)
            assertTrue("To: to@example.com" in mime)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun rejectsHeaderInjectionBeforeSending() = runBlocking {
        assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> {
            GmailClient({ "token" }, { "me@example.com" }).send("to@example.com", "Subject\r\nBcc: secret@example.com", "Body", null)
        }.failure)
    }

    @Test fun reportsProfileRejectionWithoutExposingTheResponseBody() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(403).setBody("untrusted response details"))
            val client = GmailClient({ "token" }, { "" }, server.url("/gmail/"))
            val exception = assertFailsWith<MailProviderException> { client.profile() }
            assertEquals(MailFailure.Rejected, exception.failure)
            assertEquals(403, (exception.cause as MailHttpException).statusCode)
            assertEquals("HTTP 403", exception.cause!!.message)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun distinguishesDisabledApiFromMissingPermissionsAndDomainPolicies() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "" }, server.url("/gmail/"))
            val reasons = listOf("SERVICE_DISABLED", "accessNotConfigured", "insufficientPermissions", "domainPolicy", "untrusted details")
            for (reason in reasons) {
                server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"details":[{"reason":"$reason"}],"message":"private details"}}"""))
                val exception = assertFailsWith<MailProviderException> { client.profile() }
                val disabled = reason in setOf("SERVICE_DISABLED", "accessNotConfigured")
                assertEquals(if (disabled) MailFailure.GoogleConfiguration else MailFailure.Rejected, exception.failure)
                assertEquals(reason.takeUnless { it == "untrusted details" }, (exception.cause as MailHttpException).reason)
                assertEquals("HTTP 403", exception.cause!!.message)
            }
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"errors":[{"reason":"insufficientPermissions"}]}}"""))
            assertEquals("insufficientPermissions", (assertFailsWith<MailProviderException> { client.profile() }.cause as MailHttpException).reason)
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun extractsOnlyANumericConsumerProjectFromGoogleErrors() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "" }, server.url("/gmail/"))
            for (consumer in listOf("projects/123456789012", "projects/private@example.com", "projects/123\nprivate", "projects/123?secret=value")) {
                val detail = JSONObject().put("reason", "SERVICE_DISABLED").put("metadata", JSONObject().put("consumer", consumer))
                val body = JSONObject().put("error", JSONObject().put("details", org.json.JSONArray().put(detail)))
                server.enqueue(MockResponse().setResponseCode(403).setBody(body.toString()))
                val exception = assertFailsWith<MailProviderException> { client.profile() }
                assertEquals("123456789012".takeIf { consumer == "projects/123456789012" }, (exception.cause as MailHttpException).projectNumber)
                assertEquals("HTTP 403", exception.cause!!.message)
            }
        }
    }

    @Test fun doesNotClaimSuccessForAnInvalidSendResponse() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            server.enqueue(MockResponse().setBody("{}"))
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> { client.send("to@example.com", "Subject", "Body", null) }.failure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun boundsParallelMessageFetchesAndInitiallyLoadsOnlyInbox() = runBlocking {
        MockWebServer().use { server ->
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val started = CountDownLatch(6)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val id = request.requestUrl!!.pathSegments.last()
                    if (id == "messages") return MockResponse().setBody(JSONObject().put("messages", org.json.JSONArray(
                        (0 until 8).map { JSONObject().put("id", "message$it") })).toString())
                    val count = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, count) }
                    started.countDown()
                    try {
                        if (!started.await(5, TimeUnit.SECONDS)) return MockResponse().setResponseCode(500)
                        return MockResponse().setBody(message().put("id", id).toString())
                    } finally { active.decrementAndGet() }
                }
            }
            server.start()
            val state = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/")).loadMailbox()
            assertEquals(8, state.messages.size)
            assertEquals(6, peak.get())
            assertEquals(setOf(Folder.Inbox), state.loadedFolders)
            assertEquals(9, server.requestCount)
        }
    }
}
