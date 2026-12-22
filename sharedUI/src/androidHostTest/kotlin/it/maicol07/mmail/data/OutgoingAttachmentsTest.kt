package it.maicol07.mmail.data

import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.Properties
import javax.mail.Session
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONObject

class OutgoingAttachmentsTest {
    private val directory: File = Files.createTempDirectory("outgoing").toFile()
    private val draft = Draft("to@example.com", "Subject", "Città", null)
    // Bare line endings and non-ASCII bytes would not survive a text transfer encoding.
    private val text = "a\nb\r\nc\rà".toByteArray()

    @AfterTest fun cleanUp() { directory.deleteRecursively() }

    private fun staged(vararg files: Triple<String, String, ByteArray>) = StagedAttachments(directory, files.mapIndexed { index, (name, type, bytes) ->
        OutgoingFile(name, type, File(directory, "attachment-$index").apply { writeBytes(bytes) })
    })

    private fun assertMime(bytes: ByteArray, vararg expected: Pair<String, ByteArray>) {
        val content = MimeMessage(Session.getInstance(Properties()), bytes.inputStream()).content as MimeMultipart
        assertEquals("Città", content.getBodyPart(0).content.toString().trim())
        assertEquals(expected.size + 1, content.count)
        expected.forEachIndexed { index, (name, data) ->
            val part = content.getBodyPart(index + 1) as MimeBodyPart
            assertEquals(name, part.fileName)
            assertContentEquals(data, part.inputStream.readBytes())
        }
    }

    @Test fun htmlAndAttachmentsAreNestedInOneMessage() {
        val file = OutgoingFile("a.txt", "text/plain", File(directory, "a").apply { writeBytes(text) })
        val mime = File(directory, "message.eml")
        outgoingMime("me@example.com", draft.copy(htmlBody = "<b>Città</b>"), null, listOf(file), mime)
        val content = MimeMessage(Session.getInstance(Properties()), mime.inputStream()).content as MimeMultipart
        val alternatives = content.getBodyPart(0).content as MimeMultipart
        assertEquals("<b>Città</b>", alternatives.getBodyPart(1).content.toString().trim())
        assertContentEquals(text, content.getBodyPart(1).inputStream.readBytes())
    }

    @Test fun stagingRejectsOversizedAndUnreadableDocumentsBeforeSendingAndCleansUp() = runBlocking {
        val target = File(directory, "staging")
        var sends = 0
        suspend fun stage(size: Long?, open: (String) -> java.io.InputStream?) =
            withStagedAttachments(target, listOf(OutgoingAttachment("content://test", "file", "text/plain", size)), 10, open) { sends++ }
        assertEquals(MailFailure.AttachmentTooLarge, assertFailsWith<MailProviderException> { stage(11) { error("must not open") } }.failure)
        // A wrong declared size does not bypass the limit.
        assertEquals(MailFailure.AttachmentTooLarge, assertFailsWith<MailProviderException> { stage(1) { ByteArray(11).inputStream() } }.failure)
        assertEquals(MailFailure.AttachmentUnreadable, assertFailsWith<MailProviderException> { stage(null) { null } }.failure)
        assertEquals(MailFailure.AttachmentUnreadable, assertFailsWith<MailProviderException> { stage(null) { throw SecurityException() } }.failure)
        assertEquals(0, sends)
        stage(null) { ByteArray(10).inputStream() }
        assertEquals(1, sends)
        assertFalse(target.exists())
    }

    @Test fun gmailUploadsTheMessageWithIntactAttachments() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/v1/users/me/"))
            server.enqueue(MockResponse().setBody("""{"id":"draft-1","message":{"id":"m1","threadId":"t1","payload":{"headers":[]}}}"""))
            server.enqueue(MockResponse().setBody("""{"id":"sent-1"}"""))
            val binary = Random(1).nextBytes(100_000)
            val nested = "Subject: nested\r\n\r\nBody\n".toByteArray()
            client.sendDraft("draft-1", draft, staged(Triple("perché.txt", "text/plain", text), Triple("b.bin", "application/pdf", binary), Triple("mail.eml", "message/rfc822", nested)))
            server.takeRequest()
            val request = server.takeRequest()
            assertEquals("/upload/gmail/v1/users/me/drafts/send?uploadType=multipart", request.path)
            assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/related"))
            val body = MimeMultipart(javax.mail.util.ByteArrayDataSource(request.body.readByteArray(), request.getHeader("Content-Type")))
            val metadata = JSONObject(body.getBodyPart(0).inputStream.readBytes().toString(Charsets.UTF_8))
            assertEquals("draft-1", metadata.getString("id"))
            assertEquals("t1", metadata.getJSONObject("message").getString("threadId"))
            assertTrue(body.getBodyPart(1).contentType.startsWith("message/rfc822"))
            assertMime((body.getBodyPart(1) as MimeBodyPart).rawInputStream.readBytes(), "perché.txt" to text, "b.bin" to binary, "mail.eml" to nested)
        }
    }

    @Test fun gmailForwardsTheOriginalAttachmentsAfterTheAddedOnes() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/v1/users/me/"))
            val original = "original".toByteArray()
            val metadata = """{"id":"m1","threadId":"t1","payload":{"partId":"","mimeType":"multipart/mixed","headers":[{"name":"Message-ID","value":"<m1@example.com>"}],"parts":[
                {"partId":"1","filename":"original.txt","mimeType":"text/plain","body":{"attachmentId":"a1","size":${original.size}}}]}}"""
            repeat(3) { server.enqueue(MockResponse().setBody(metadata)) }
            server.enqueue(MockResponse().setBody("""{"size":${original.size},"data":"${java.util.Base64.getUrlEncoder().encodeToString(original)}"}"""))
            server.enqueue(MockResponse().setBody("""{"id":"sent-1"}"""))
            client.sendDraft("draft-1", draft.copy(source = DraftSource("m1", DraftKind.Forward), bcc = "hidden@example.com"), staged(Triple("added.txt", "text/plain", text)))
            repeat(4) { server.takeRequest() }
            val request = server.takeRequest()
            val body = MimeMultipart(javax.mail.util.ByteArrayDataSource(request.body.readByteArray(), request.getHeader("Content-Type")))
            val mime = (body.getBodyPart(1) as MimeBodyPart).rawInputStream.readBytes()
            assertMime(mime, "added.txt" to text, "original.txt" to original)
            assertTrue("Bcc: hidden@example.com" in String(mime))
            assertTrue("In-Reply-To: <m1@example.com>" in String(mime))
        }
    }

    @Test fun gmailRejectsAnEncodedMessageAboveItsLimitWithoutUploading() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GmailClient({ "token" }, { "me@example.com" }, server.url("/gmail/v1/users/me/"))
            server.enqueue(MockResponse().setBody("""{"id":"draft-1","message":{"id":"m1","payload":{"headers":[]}}}"""))
            val files = staged(Triple("big.bin", "application/octet-stream", ByteArray(28 * 1024 * 1024)))
            assertEquals(MailFailure.AttachmentTooLarge, assertFailsWith<MailProviderException> { client.sendDraft("draft-1", draft, files) }.failure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun easStreamsTheMessageInsideWbxmlAndReportsRejectedSizeOnce() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = EasClient(EasCredentials("https://exchange.example.com", "user", "test-password", "user@example.com"), "device", server.url("/eas"))
            server.enqueue(MockResponse())
            val binary = Random(2).nextBytes(200_000)
            client.send(draft, staged(Triple("a.txt", "text/plain", text), Triple("b.bin", "image/png", binary)))
            val request = server.takeRequest()
            assertEquals("SendMail", request.requestUrl!!.queryParameter("Cmd"))
            val sent = request.body.readByteArray()
            assertEquals(sent.size.toString(), request.getHeader("Content-Length"))
            // Opaque data: 0xC3, a multi-byte length, the message and the closing tokens.
            val mime = File(directory, "message.eml").readBytes()
            val wire = Buffer().write(sent)
            val start = wire.indexOf(okio.ByteString.of(*mime)).toInt()
            assertTrue(start > 0)
            assertContentEquals(EasWbxml.encode(EasElement("21:Mime", opaque = mime)).let { it.copyOfRange(7, it.size - mime.size - 1) },
                sent.copyOfRange(start - 4, start))
            assertMime(mime, "a.txt" to text, "b.bin" to binary)
            server.enqueue(MockResponse().setResponseCode(413))
            assertEquals(MailFailure.AttachmentTooLarge, assertFailsWith<MailProviderException> { client.send(draft, staged(Triple("a.txt", "text/plain", text))) }.failure)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun graphUploadsSmallFilesInlineAndLargeOnesInRangesWithoutTheToken() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            val large = Random(3).nextBytes(4 * 1024 * 1024)
            val chunk = 3 * 1024 * 1024
            server.enqueue(MockResponse().setBody("""{"id":"d"}"""))
            server.enqueue(MockResponse().setBody("""{"value":[]}"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"small"}"""))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"uploadUrl":"${server.url("/outlook/session?authtoken=x")}"}"""))
            server.enqueue(MockResponse().setBody("""{"NextExpectedRanges":["$chunk"]}"""))
            server.enqueue(MockResponse().setResponseCode(201))
            server.enqueue(MockResponse().setResponseCode(202))
            client.sendDraft("d", draft, staged(Triple("a.txt", "text/plain", text), Triple("b.bin", "application/pdf", large)).files)
            assertEquals("PATCH", server.takeRequest().method)
            server.takeRequest()
            val small = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals("a.txt", small.getString("name"))
            assertContentEquals(text, Base64.getDecoder().decode(small.getString("contentBytes")))
            val session = server.takeRequest()
            assertEquals("/v1.0/me/messages/d/attachments/createUploadSession", session.path)
            assertEquals(large.size, JSONObject(session.body.readUtf8()).getJSONObject("AttachmentItem").getInt("size"))
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertNull(first.getHeader("Authorization"))
            assertEquals("bytes 0-${chunk - 1}/${large.size}", first.getHeader("Content-Range"))
            assertEquals("bytes $chunk-${large.size - 1}/${large.size}", second.getHeader("Content-Range"))
            assertContentEquals(large, first.body.readByteArray() + second.body.readByteArray())
            assertEquals("/v1.0/me/messages/d/send", server.takeRequest().path)
        }
    }

    @Test fun graphRemovesFilesLeftByAFailedAttemptButKeepsTheDraftsOwn() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = GraphClient({ "token" }, server.url("/v1.0/"))
            fun listed(vararg ids: String) = MockResponse().setBody("""{"value":[${ids.joinToString(",") {
                """{"id":"$it","name":"$it","size":1,"contentType":"text/plain","@odata.type":"#microsoft.graph.fileAttachment"}""" }}]}""")
            server.enqueue(MockResponse().setBody("""{"id":"d"}"""))
            server.enqueue(listed("own"))
            // The server may have stored the file even though its response was lost.
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val files = staged(Triple("a.txt", "text/plain", text)).files
            assertEquals(MailFailure.Network, assertFailsWith<MailProviderException> { client.sendDraft("d", draft, files) }.failure)
            assertEquals(3, server.requestCount)
            repeat(3) { server.takeRequest() }
            server.enqueue(MockResponse().setBody("""{"id":"d"}"""))
            server.enqueue(listed("own", "leftover"))
            server.enqueue(MockResponse().setResponseCode(204))
            server.enqueue(MockResponse().setResponseCode(202))
            // The user removed the file before trying again.
            client.sendDraft("d", draft)
            repeat(2) { server.takeRequest() }
            val deleted = server.takeRequest()
            assertEquals("DELETE /v1.0/me/messages/d/attachments/leftover", "${deleted.method} ${deleted.path}")
            assertEquals("/v1.0/me/messages/d/send", server.takeRequest().path)
        }
    }
}
