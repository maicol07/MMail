package it.maicol07.mmail.data

import java.util.Base64
import java.io.File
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
import org.json.JSONArray
import org.json.JSONObject

class GmailClientTest {
    @Test fun fetchesSummariesWithoutPartDataAndStreamsMessageTextWithoutAttachmentContent() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            val full = message()
            val metadata = JSONObject(full.toString())
            val parts = metadata.getJSONObject("payload").getJSONArray("parts")
            for (i in 0 until parts.length()) parts.getJSONObject(i).getJSONObject("body").remove("data")
            full.getJSONObject("payload").getJSONArray("parts").getJSONObject(2).getJSONObject("body").put("data", "AP-AKg==")
            server.enqueue(MockResponse().setBody(metadata.toString()))
            server.enqueue(MockResponse().setBody(full.toString()))
            val mail = client.loadMessage(client.decode(full))
            assertEquals("Hello", mail.body)
            assertEquals("<b>Hello</b>", mail.htmlBody)
            assertTrue(mail.hasAttachments)
            assertFalse("data" in server.takeRequest().requestUrl!!.queryParameter("fields")!!)
            assertEquals("full", server.takeRequest().requestUrl!!.queryParameter("format"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun listsUnnamedInlineImagesByContentId() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            val value = message()
            value.getJSONObject("payload").getJSONArray("parts").put(2, JSONObject(
                """{"partId":"2","filename":"","mimeType":"image/png","headers":[{"name":"Content-Id","value":"<logo@id>"}],"body":{"attachmentId":"a","size":4}}"""))
            server.enqueue(MockResponse().setBody(value.toString()))
            assertEquals(listOf(MailAttachment("2", "image.png", "image/png", size = 4, contentId = "logo@id")), client.loadAttachments(client.decode(value)))
        }
    }

    @Test fun downloadsBothExternalAndInlineAttachmentBodies() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            val value = message()
            val part = value.getJSONObject("payload").getJSONArray("parts").getJSONObject(2)
                .put("partId", "2").put("body", JSONObject().put("attachmentId", "file/ID=").put("size", 4))
            val mail = client.decode(value)
            server.enqueue(MockResponse().setBody(value.toString()))
            val attachment = client.loadAttachments(mail).single()
            assertEquals("file.pdf", attachment.name)
            assertEquals(4L, attachment.size)
            assertFalse("data" in server.takeRequest().requestUrl!!.queryParameter("fields")!!)
            val bytes = byteArrayOf(0, -1, -128, 42)
            server.enqueue(MockResponse().setBody(value.toString()))
            server.enqueue(MockResponse().setBody(JSONObject().put("data", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)).toString()))
            val destination = File.createTempFile("gmail-attachment", ".bin").apply { deleteOnExit() }
            client.downloadAttachment(mail, attachment, destination)
            assertContentEquals(bytes, destination.readBytes())
            server.takeRequest()
            assertEquals("/gmail/messages/Opaque%2FID=/attachments/file%2FID=", server.takeRequest().path)
            part.put("body", JSONObject().put("size", 4).put("data", Base64.getUrlEncoder().encodeToString(bytes)))
            server.enqueue(MockResponse().setBody(value.toString()))
            server.enqueue(MockResponse().setBody(value.toString()))
            client.downloadAttachment(mail, attachment, destination)
            assertContentEquals(bytes, destination.readBytes())
            server.takeRequest()
            server.takeRequest()
            part.getJSONObject("body").put("size", 5)
            server.enqueue(MockResponse().setBody(value.toString()))
            server.enqueue(MockResponse().setBody(value.toString()))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.downloadAttachment(mail, attachment, destination) }.failure)
            assertEquals(7, server.requestCount)
        }
    }

    @Test fun historySyncRefetchesChangedMessagesRemovesDeletedOnesAndReloadsWhenExpired() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            val known = client.decode(message()).copy(htmlBody = "<p>Opened</p>")
            val state = MailboxState(listOf(known, known.copy(id = "deleted")), loadedFolders = setOf(Folder.Inbox), mailboxSyncCursor = "100")
            server.dispatcher = object : Dispatcher() {
                private val queued = ArrayDeque(listOf(
                    """{"history":[{"id":"101","labelsRemoved":[{"message":{"id":"Opaque/ID="},"labelIds":["UNREAD"]}]},{"id":"102","messagesDeleted":[{"message":{"id":"deleted"}}]}],"historyId":"102","nextPageToken":"p2"}""",
                    """{"history":[{"id":"103","messagesAdded":[{"message":{"id":"gone"}}]}],"historyId":"103"}"""))
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.requestUrl!!.encodedPath.endsWith("/history") -> MockResponse().setBody(queued.removeFirst())
                    request.requestUrl!!.encodedPath.endsWith("/gone") -> MockResponse().setResponseCode(404)
                    else -> MockResponse().setBody(message().put("labelIds", org.json.JSONArray(listOf("INBOX"))).toString())
                }
            }
            val synced = client.sync(state)
            assertEquals(listOf("Opaque/ID="), synced.messages.map { it.id })
            assertFalse(synced.messages.single().unread)
            assertEquals("<p>Opened</p>", synced.messages.single().htmlBody)
            assertEquals("103", synced.mailboxSyncCursor)
            val history = server.takeRequest().requestUrl!!
            assertEquals("100", history.queryParameter("startHistoryId"))
            assertEquals("p2", server.takeRequest().requestUrl!!.queryParameter("pageToken"))

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.requestUrl!!.encodedPath.endsWith("/history") -> MockResponse().setResponseCode(404)
                    request.requestUrl!!.encodedPath.endsWith("/profile") -> MockResponse().setBody("""{"emailAddress":"me@example.com","historyId":"500"}""")
                    else -> MockResponse().setBody("""{}""")
                }
            }
            val reloaded = client.sync(synced)
            assertEquals("500", reloaded.mailboxSyncCursor)
            assertTrue(reloaded.messages.isEmpty())
            assertEquals(setOf(Folder.Inbox), reloaded.loadedFolders)
        }
    }

    @Test fun searchCombinesTermsWithTheFolderAndPagesWithItsToken() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            server.enqueue(MockResponse().setBody("""{"messages":[{"id":"Opaque/ID="}],"nextPageToken":"token-2"}"""))
            server.enqueue(MockResponse().setBody(message().toString()))
            val first = client.search(MailboxState(), Folder.Inbox, "from:alice", null)
            val inbox = server.takeRequest().requestUrl!!
            assertEquals("(from:alice)", inbox.queryParameter("q"))
            assertEquals("INBOX", inbox.queryParameter("labelIds"))
            server.takeRequest()
            assertEquals(ServerSearch(Folder.Inbox, "from:alice", "token-2"), first.search)
            assertTrue(first.nextPages.isEmpty())
            server.enqueue(MockResponse().setBody("""{}"""))
            val archive = client.search(first, Folder.Archive, "from:alice", "token-2")
            val request = server.takeRequest().requestUrl!!
            assertEquals("-in:inbox -in:trash -in:spam -in:drafts (from:alice)", request.queryParameter("q"))
            assertNull(request.queryParameter("labelIds"))
            assertEquals("token-2", request.queryParameter("pageToken"))
            assertEquals(ServerSearch(Folder.Archive, "from:alice", null), archive.search)
        }
    }

    @Test fun draftsKeepTheirThreadAreFoundByMessageIdAndSendThroughTheDraftsApi() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            server.enqueue(MockResponse().setBody("""{"id":"draft-1","message":{"id":"m1"}}"""))
            assertEquals("draft-1", client.saveDraft(null, Draft("partial@", "Subject", "Body", null)))
            val created = server.takeRequest()
            assertEquals("POST", created.method)
            assertEquals("/gmail/drafts", created.path)
            val raw = String(Base64.getUrlDecoder().decode(JSONObject(created.body.readUtf8()).getJSONObject("message").getString("raw")))
            assertTrue("To: partial@" in raw)
            server.enqueue(MockResponse().setBody("""{"id":"draft-1","message":{"id":"m1","threadId":"t1","payload":{"headers":[{"name":"In-Reply-To","value":"<original@example.com>"}]}}}"""))
            server.enqueue(MockResponse().setBody("""{"id":"draft-1","message":{"id":"m2"}}"""))
            client.saveDraft("draft-1", Draft("to@example.com", "Subject", "Body", null))
            server.takeRequest()
            val updated = server.takeRequest()
            assertEquals("PUT", updated.method)
            assertEquals("/gmail/drafts/draft-1", updated.path)
            val resource = JSONObject(updated.body.readUtf8())
            assertEquals("draft-1", resource.getString("id"))
            assertEquals("t1", resource.getJSONObject("message").getString("threadId"))
            assertTrue("In-Reply-To: <original@example.com>" in String(Base64.getUrlDecoder().decode(resource.getJSONObject("message").getString("raw"))))
            val m2 = Mail("m2", "", "", "Subject", "Body", Folder.Drafts)
            val m2Metadata = """{"id":"m2","payload":{"headers":[{"name":"Message-ID","value":"<m2@example.com>"}]}}"""
            server.enqueue(MockResponse().setBody(m2Metadata))
            server.enqueue(MockResponse().setBody("""{"drafts":[{"id":"draft-1","message":{"id":"m2"}}]}"""))
            assertEquals("draft-1", client.draftId(m2))
            server.takeRequest()
            assertEquals("rfc822msgid:<m2@example.com>", server.takeRequest().requestUrl!!.queryParameter("q"))
            // A search index that has not caught up falls back to scanning every draft.
            server.enqueue(MockResponse().setBody(m2Metadata))
            server.enqueue(MockResponse().setBody("""{}"""))
            server.enqueue(MockResponse().setBody("""{"drafts":[{"id":"draft-0","message":{"id":"m0"}}],"nextPageToken":"p2"}"""))
            server.enqueue(MockResponse().setBody("""{"drafts":[{"id":"draft-1","message":{"id":"m2"}}]}"""))
            assertEquals("draft-1", client.draftId(m2))
            repeat(2) { server.takeRequest() }
            assertNull(server.takeRequest().requestUrl!!.queryParameter("q"))
            assertEquals("p2", server.takeRequest().requestUrl!!.queryParameter("pageToken"))
            server.enqueue(MockResponse().setBody("""{"id":"draft-1","message":{"id":"m2","threadId":"t1","payload":{"headers":[]}}}"""))
            server.enqueue(MockResponse().setBody("""{"id":"sent-1"}"""))
            client.sendDraft("draft-1", Draft("to@example.com", "Subject", "Body", null))
            server.takeRequest()
            assertEquals("/gmail/drafts/send", server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(204))
            client.deleteDraft("draft-1")
            val deleted = server.takeRequest()
            assertEquals("DELETE", deleted.method)
            assertEquals("/gmail/drafts/draft-1", deleted.path)
            assertEquals(Folder.Drafts, client.decode(message().put("labelIds", JSONArray(listOf("DRAFT")))).folder)
            assertFalse(Folder.Archive in client.decode(message().put("labelIds", JSONArray(listOf("DRAFT")))).labels)
        }
    }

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

    @Test fun unknownCharsetsAndMalformedSendersDoNotFailTheMessage() {
        val payload = message().getJSONObject("payload")
        payload.getJSONArray("headers").put(0, JSONObject().put("name", "From").put("value", "Broken <<sender"))
        payload.getJSONArray("parts").getJSONObject(0).put("headers", org.json.JSONArray().put(
            JSONObject().put("name", "Content-Type").put("value", "text/plain; charset=x-unknown-charset")))
        val mail = GmailClient({ "token" }, { "me@example.com" }).decode(message().put("payload", payload))
        assertEquals("Hello", mail.body)
        assertEquals("Broken <<sender" to "", mail.sender to mail.address)
        assertEquals(1_700_000_000_000L, mail.receivedAt)
        assertEquals("https://mail.google.com/mail/?authuser=me%40example.com#all/Opaque/ID=", mail.webLink)
    }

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
            val detail = server.takeRequest().requestUrl!!
            assertEquals("/gmail/messages/Opaque%2FID=", detail.encodedPath)
            assertEquals("metadata", detail.queryParameter("format"))
            assertTrue("threadId" in detail.queryParameter("fields")!!.split(","))
            assertEquals("thread", state.messages.single().conversationId)
            assertTrue("Content-Type" in detail.queryParameterValues("metadataHeaders"))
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
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> { client.send(Draft("to@example.com", "Subject", "Body", null)) }.failure)
            val sent = JSONObject(server.takeRequest().body.readUtf8())
            val mime = Base64.getUrlDecoder().decode(sent.getString("raw")).toString(Charsets.UTF_8)
            assertTrue("To: to@example.com" in mime)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun rejectsHeaderInjectionBeforeSending() = runBlocking {
        assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> {
            GmailClient({ "token" }, { "me@example.com" }).send(Draft("to@example.com", "Subject\r\nBcc: secret@example.com", "Body", null))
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
            for (reason in listOf("rateLimitExceeded", "userRateLimitExceeded")) {
                server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"errors":[{"reason":"$reason"}]}}"""))
                assertEquals(MailFailure.Throttled, assertFailsWith<MailProviderException> { client.profile() }.failure)
            }
            assertEquals(8, server.requestCount)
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
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> { client.send(Draft("to@example.com", "Subject", "Body", null)) }.failure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun largeHistoryReloadsTheInboxInsteadOfFetchingEveryChange() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setBody(when (val id = request.requestUrl!!.pathSegments.last()) {
                    "history" -> JSONObject().put("historyId", "900").put("nextPageToken", "p2").put("history", JSONArray((0 until 500).map {
                        JSONObject().put("labelsRemoved", JSONArray().put(JSONObject().put("message", JSONObject().put("id", "m$it")))) })).toString()
                    "profile" -> """{"historyId":"1000"}"""
                    "messages" -> """{"messages":[{"id":"mixed"},{"id":"plain"}],"nextPageToken":"older"}"""
                    // The metadata format has headers but neither MIME parts nor a body.
                    else -> """{"id":"$id","internalDate":"1700000000000","labelIds":["INBOX"],"snippet":"Preview","payload":{"headers":[
                        {"name":"From","value":"Alice <alice@example.com>"},{"name":"Content-Type","value":"${if (id == "mixed") "multipart/mixed; boundary=x" else "text/plain"}"}]}}"""
                })
            }
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/"))
            val synced = client.sync(MailboxState(loadedFolders = setOf(Folder.Inbox), mailboxSyncCursor = "100"))
            assertEquals("1000", synced.mailboxSyncCursor)
            assertEquals(listOf("mixed" to true, "plain" to false), synced.messages.map { it.id to it.hasAttachments })
            assertEquals("Preview", synced.messages.first().body)
            // One history page, the profile, one list page and its two summaries.
            assertEquals(5, server.requestCount)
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
                    if (id == "profile") return MockResponse().setBody("""{"historyId":"42"}""")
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
            assertEquals("42", state.mailboxSyncCursor)
            assertEquals(10, server.requestCount)
        }
    }
}
