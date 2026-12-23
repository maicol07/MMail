package it.maicol07.mmail.data

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.io.File

class EasClientTest {
    @Test fun listsAttachmentReferencesFromFetchedMessageProperties() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = EasClient(credentials, "device", server.url("/eas"))
            server.enqueue(response(folders()))
            client.loadFolders()
            server.enqueue(response(sync("key1")))
            server.enqueue(response(sync("key2", eas("0:Commands", eas("0:Add", eas("0:ServerId", "id"), message())))))
            val mail = client.loadFolder(MailboxState(), Folder.Inbox).messages.single()
            server.enqueue(response(eas("20:ItemOperations", eas("20:Status", "1"), eas("20:Response", eas("20:Fetch",
                eas("20:Status", "1"), eas("0:CollectionId", "Folder/A"), eas("0:ServerId", "id"),
                eas("20:Properties", eas("17:Attachments", eas("17:Attachment", eas("17:FileReference", "Opaque/Ref="),
                    eas("17:DisplayName", "file.pdf"), eas("17:EstimatedDataSize", "2048"), eas("17:ContentId", "logo@id"), eas("17:ContentType", "application/pdf")))))))))
            assertEquals(listOf(MailAttachment("Opaque/Ref=", "file.pdf", "application/pdf", size = 2048, contentId = "logo@id")), client.loadAttachments(mail))
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun downloadsBinaryAttachmentsWithoutUtf8CorruptionAndChecksStatus() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = EasClient(credentials, "device", server.url("/eas"))
            val attachment = MailAttachment("opaque/Reference=", "file.pdf", "application/pdf")
            val bytes = byteArrayOf(0, -1, -128, 42)
            fun result(status: String, reference: String) = eas("20:ItemOperations", eas("20:Status", "1"), eas("20:Response",
                eas("20:Fetch", eas("20:Status", status), eas("17:FileReference", reference),
                    eas("20:Properties", EasElement("20:Data", opaque = bytes)))))
            server.enqueue(response(result("1", attachment.id)))
            val destination = File.createTempFile("eas-attachment", ".bin").apply { deleteOnExit() }
            client.downloadAttachment(attachment, destination)
            assertContentEquals(bytes, destination.readBytes())
            val request = server.takeRequest()
            assertEquals("ItemOperations", request.requestUrl!!.queryParameter("Cmd"))
            assertEquals(attachment.id, EasWbxml.decode(request.body.readByteArray()).child("20:Fetch")!!.value("17:FileReference"))
            server.enqueue(response(result("6", attachment.id)))
            assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> { client.downloadAttachment(attachment, destination) }.failure)
            server.enqueue(response(result("1", "other")))
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> { client.downloadAttachment(attachment, destination) }.failure)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun syncContinuesFromThePersistedKeyAfterRestartAndResyncsAnInvalidKey() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val first = EasClient(credentials, "device", server.url("/eas"))
            server.enqueue(response(folders()))
            first.loadFolders()
            server.enqueue(response(sync("key1")))
            server.enqueue(response(sync("key2", eas("0:Commands", eas("0:Add", eas("0:ServerId", "id"), message())))))
            val loaded = first.loadFolder(MailboxState(), Folder.Inbox)
            assertEquals(mapOf(Folder.Inbox to "key2"), loaded.syncCursors)
            repeat(3) { server.takeRequest() }

            // A new client (process restart) relies on the cached cursor and on IDs that encode their location.
            val restarted = EasClient(credentials, "device", server.url("/eas"))
            server.enqueue(response(folders()))
            server.enqueue(response(sync("key3", eas("0:Commands", eas("0:Add", eas("0:ServerId", "id2"), message())))))
            val synced = restarted.sync(loaded)
            server.takeRequest()
            assertEquals("key2", EasWbxml.decode(server.takeRequest().body.readByteArray()).child("0:Collections")!!.child("0:Collection")!!.value("0:SyncKey"))
            assertEquals(2, synced.messages.size)
            assertEquals("key3", synced.syncCursors[Folder.Inbox])
            server.enqueue(response(sync("key4", eas("0:Responses", eas("0:Change", eas("0:ServerId", "id"), eas("0:Status", "1"))))))
            restarted.setRead(loaded.messages.single().id, true)
            server.takeRequest()

            val invalid = eas("0:Sync", eas("0:Collections", eas("0:Collection", eas("0:Status", "3"), eas("0:CollectionId", "Folder/A"), eas("0:SyncKey", "0"))))
            server.enqueue(response(folders()))
            server.enqueue(response(invalid))
            server.enqueue(response(sync("fresh1")))
            server.enqueue(response(sync("fresh2", eas("0:Commands", eas("0:Add", eas("0:ServerId", "id3"), message())))))
            val resynced = restarted.sync(synced)
            assertEquals(1, resynced.messages.size)
            assertEquals("fresh2", resynced.syncCursors[Folder.Inbox])
            server.takeRequest(); server.takeRequest()
            assertEquals("0", EasWbxml.decode(server.takeRequest().body.readByteArray()).child("0:Collections")!!.child("0:Collection")!!.value("0:SyncKey"))
        }
    }

    @Test fun searchesTheFolderAndFetchesReadOnlyHitsByLongId() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = EasClient(credentials, "device", server.url("/eas"))
            server.enqueue(response(folders()))
            client.loadFolders()
            server.takeRequest()
            val synced = client.decode("synced", Folder.Inbox, message())
            fun hit(id: String, subject: String) = eas("15:Result", eas("0:Class", "Email"), eas("15:LongId", id), eas("0:CollectionId", "Folder/A"),
                eas("15:Properties", *message().children.map { if (it.tag == "2:Subject") eas("2:Subject", subject) else it }.toTypedArray()))
            server.enqueue(response(eas("15:Search", eas("15:Status", "1"), eas("15:Response", eas("15:Store", eas("15:Status", "1"),
                hit("Long/1", "Subject"), hit("Long/2", "Other"), eas("15:Range", "0-49"), eas("15:Total", "60"))))))
            val found = client.search(MailboxState(listOf(synced)), Folder.Inbox, "hello", null)
            val store = EasWbxml.decode(server.takeRequest().body.readByteArray()).child("15:Store")!!
            val query = store.child("15:Query")!!.child("15:And")!!
            assertEquals("Folder/A", query.value("0:CollectionId"))
            assertEquals("hello", query.value("15:FreeText"))
            assertEquals("0-49", store.child("15:Options")!!.value("15:Range"))
            assertNotNull(store.child("15:Options")!!.child("15:RebuildResults"))
            // The first hit duplicates the synced message and is dropped.
            val hit = found.messages.last()
            assertEquals(listOf("synced", "~Long/2"), found.messages.map { it.id })
            assertTrue(hit.readOnly)
            assertEquals(ServerSearch(Folder.Inbox, "hello", "50"), found.search)
            server.enqueue(response(eas("20:ItemOperations", eas("20:Status", "1"), eas("20:Response", eas("20:Fetch",
                eas("20:Status", "1"), eas("15:LongId", "Long/2"), eas("20:Properties", *message().children.toTypedArray()))))))
            val opened = client.loadMessage(hit)
            assertTrue(opened.readOnly)
            assertEquals("Long/2", EasWbxml.decode(server.takeRequest().body.readByteArray()).child("20:Fetch")!!.value("15:LongId"))
            assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> { client.setRead(hit.id, true) }.failure)
            server.enqueue(response(eas("15:Search", eas("15:Status", "1"), eas("15:Response", eas("15:Store", eas("15:Status", "1"),
                eas("15:Result"), eas("15:Total", "60"))))))
            val last = client.search(found, Folder.Inbox, "hello", "50")
            val options = EasWbxml.decode(server.takeRequest().body.readByteArray()).child("15:Store")!!.child("15:Options")!!
            assertEquals("50-99", options.value("15:Range"))
            assertNull(options.child("15:RebuildResults"))
            assertNull(last.search!!.next)
        }
    }

    @Test fun keepsBinaryConversationIdsApart() {
        val client = EasClient(credentials, "device")
        // Neither is valid UTF-8, so decoding them as text would make them equal.
        val ids = listOf(byteArrayOf(-1, 1), byteArrayOf(-2, 1)).map { bytes ->
            val data = message().let { it.copy(children = it.children + EasElement("22:ConversationId", opaque = bytes)) }
            client.decode("id", Folder.Inbox, EasWbxml.decode(EasWbxml.encode(data))).conversationId
        }
        assertEquals(listOf<String?>("ff01", "fe01"), ids)
    }

    private val credentials = EasCredentials("https://exchange.example.com", "DOMAIN\\user", "test-password", "user@example.com")
    private fun response(root: EasElement): MockResponse = MockResponse().setBody(Buffer().write(EasWbxml.encode(root)))
    private fun folders() = eas("7:FolderSync", eas("7:Status", "1"), eas("7:SyncKey", "folders-key"), eas("7:Changes",
        eas("7:Add", eas("7:ServerId", "Folder/A"), eas("7:ParentId", "0"), eas("7:DisplayName", "Inbox"), eas("7:Type", "2")),
        eas("7:Add", eas("7:ServerId", "Custom"), eas("7:ParentId", "Folder/A"), eas("7:DisplayName", "Projects"), eas("7:Type", "12"))))
    private fun sync(key: String, vararg children: EasElement) = eas("0:Sync", eas("0:Collections", eas("0:Collection",
        eas("0:Status", "1"), eas("0:CollectionId", "Folder/A"), eas("0:SyncKey", key), *children)))
    private fun message() = eas("0:ApplicationData", eas("2:From", "Alice <alice@example.com>"), eas("2:To", "user@example.com"),
        eas("2:Subject", "Subject"), eas("2:Read", "0"), eas("2:DateReceived", "2026-11-04T12:00:00.000Z"),
        eas("17:Body", eas("17:Type", "2"), eas("17:Data", "<b>Hello</b>")))

    @Test fun matchesTheFolderSyncWireFixtureAndHandlesOpaqueUtf8() {
        val request = eas("7:FolderSync", eas("7:SyncKey", "0"))
        assertContentEquals(byteArrayOf(3, 1, 106, 0, 0, 7, 0x56, 0x52, 3, 0x30, 0, 1, 1), EasWbxml.encode(request))
        assertEquals(request, EasWbxml.decode(EasWbxml.encode(request)))
        val opaque = EasElement("17:Data", opaque = "Città".toByteArray())
        assertEquals("Città", EasWbxml.decode(EasWbxml.encode(opaque)).text)
        assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> {
            EasWbxml.decode(byteArrayOf(3, 1, 106, 0, 0, 17, 0x4b, 0xc3.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x7f))
        }.failure)
    }
    @Test fun discoversFoldersPagesMessagesAndChecksMutationStatus() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = EasClient(credentials, "test-device", server.url("/Microsoft-Server-ActiveSync"))
            server.enqueue(response(folders()))
            val folders = client.loadFolders()
            assertEquals(Folder.Inbox, folders.last().parent)
            val request = server.takeRequest()
            assertEquals("FolderSync", request.requestUrl!!.queryParameter("Cmd"))
            assertEquals("14.1", request.getHeader("MS-ASProtocolVersion"))
            server.enqueue(response(sync("key1")))
            server.enqueue(response(sync("key2", eas("0:Commands", eas("0:Add", eas("0:ServerId", "Opaque/ID="), message())), eas("0:MoreAvailable"))))
            val loaded = client.loadFolder(MailboxState(), Folder.Inbox)
            assertEquals("Hello", loaded.messages.single().body)
            val mailbox = loaded.copy(folders = folders)
            assertEquals(1, mailbox.unreadIn(Folder.Inbox))
            assertEquals(0, mailbox.setRead(loaded.messages.single().id, true).unreadIn(Folder.Inbox))
            assertEquals(1, mailbox.move(loaded.messages.single().id, Folder("Custom")).unreadIn(Folder("Custom")))
            assertEquals(0, mailbox.copy(messages = mailbox.messages.map { it.copy(readOnly = true) }).unreadIn(Folder.Inbox))
            assertEquals("<b>Hello</b>", loaded.messages.single().htmlBody)
            assertTrue(loaded.hasMore(Folder.Inbox))
            server.takeRequest(); server.takeRequest()
            server.enqueue(response(sync("key3", eas("0:Responses", eas("0:Change", eas("0:ServerId", "Opaque/ID="), eas("0:Status", "1"))))))
            client.setRead(loaded.messages.single().id, false)
            val change = EasWbxml.decode(server.takeRequest().body.readByteArray()).child("0:Collections")!!.child("0:Collection")!!
            assertEquals("0", change.child("0:Commands")!!.child("0:Change")!!.child("0:ApplicationData")!!.value("2:Read"))
            server.enqueue(response(sync("key4")))
            client.loadMore(loaded, Folder.Inbox)
            val next = EasWbxml.decode(server.takeRequest().body.readByteArray())
            assertEquals("key3", next.child("0:Collections")!!.child("0:Collection")!!.value("0:SyncKey"))
            server.enqueue(response(sync("key5", eas("0:Responses", eas("0:Change", eas("0:ServerId", "Opaque/ID="), eas("0:Status", "6"))))))
            assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> { client.setRead(loaded.messages.single().id, true) }.failure)
        }
    }
    @Test fun rejectsDevicePoliciesAndNeverRetriesSending() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = EasClient(credentials, "device", server.url("/eas"))
            server.enqueue(MockResponse().setResponseCode(449))
            assertEquals(MailFailure.DevicePolicy, assertFailsWith<MailProviderException> { client.loadFolders() }.failure)
            server.takeRequest()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            assertEquals(MailFailure.SendUncertain, assertFailsWith<MailProviderException> { client.send(Draft("to@example.com", "Subject", "Body", null)) }.failure)
            assertEquals(2, server.requestCount)
        }
    }
    @Test fun repliesAndForwardsReferenceTheOriginalAndKeepBccInTheMime() = runBlocking {
        val id = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("folder".toByteArray()) + ":server-id"
        for ((kind, command) in listOf(DraftKind.ReplyAll to "SmartReply", DraftKind.Forward to "SmartForward")) MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse())
            EasClient(credentials, "device", server.url("/eas"))
                .send(Draft("to@example.com", "Subject", "Body", DraftSource(id, kind), cc = "copy@example.com", bcc = "hidden@example.com"))
            val request = server.takeRequest()
            assertEquals(command, request.requestUrl!!.queryParameter("Cmd"))
            val bytes = request.body.readByteArray()
            val root = EasWbxml.decode(bytes)
            assertEquals("21:$command", root.tag)
            assertEquals("folder" to "server-id", root.child("21:Source")!!.let { it.value("21:FolderId") to it.value("21:ItemId") })
            val mime = String(bytes)
            assertTrue("Cc: copy@example.com" in mime)
            assertTrue("Bcc: hidden@example.com" in mime)
        }
    }
    @Test fun rejectsInsecureOrCredentialBearingEndpoints() {
        assertEquals("/Microsoft-Server-ActiveSync", easEndpoint("https://exchange.example.com").encodedPath)
        for (url in listOf("http://exchange.example.com", "https://user:password@exchange.example.com", "https://exchange.example.com/?redirect=other")) {
            assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> { easEndpoint(url) }.failure)
        }
    }
}
