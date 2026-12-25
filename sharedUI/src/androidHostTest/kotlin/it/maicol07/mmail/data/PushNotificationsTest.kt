package it.maicol07.mmail.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer

class PushNotificationsTest {

    @Test
    fun notificationOptionsRespectGlobalAndPerAccountToggles() {
        val base = NotificationOptions(
            enabled = true,
            instantEnabled = true,
            syncInterval = SyncInterval.Instant,
            accounts = mapOf(
                "Outlook:a" to AccountNotificationOptions(enabled = true, instantEnabled = false),
                "Google:b" to AccountNotificationOptions(enabled = false, instantEnabled = true),
            ),
        )
        assertTrue(base.isAccountNotificationsEnabled("Outlook:a"))
        assertFalse(base.isAccountInstantEnabled("Outlook:a"))
        assertFalse(base.isAccountNotificationsEnabled("Google:b"))
        assertFalse(base.isAccountInstantEnabled("Google:b"))
        assertTrue(base.isAccountNotificationsEnabled("ExchangeActiveSync:c"))
        assertTrue(base.isAccountInstantEnabled("ExchangeActiveSync:c"))
        assertEquals(15L, base.effectivePeriodicMinutes())
        assertNull(base.copy(syncInterval = SyncInterval.Manual).effectivePeriodicMinutes())
        assertEquals(30L, base.copy(syncInterval = SyncInterval.Minutes30).effectivePeriodicMinutes())
    }

    @Test
    fun quickActionsKeepTheirOrder() {
        val actions = listOf(NotificationQuickAction.Reply, NotificationQuickAction.MarkRead, NotificationQuickAction.Delete)
        assertEquals(actions, NotificationPreferencesStore.decodeActions(NotificationPreferencesStore.encodeActions(actions)))
        assertEquals(emptyList(), NotificationPreferencesStore.decodeActions(NotificationPreferencesStore.encodeActions(emptyList())))
        assertEquals(listOf(NotificationQuickAction.Star), NotificationPreferencesStore.decodeActions("Unknown,Star,Star"))
    }

    @Test
    fun accountsJsonRoundTripsCleanly() {
        val original = mapOf(
            "Outlook:user-1" to AccountNotificationOptions(enabled = true, instantEnabled = false),
            "Google:alice@example.com" to AccountNotificationOptions(enabled = false, instantEnabled = true),
        )
        val encoded = NotificationPreferencesStore.encodeAccounts(original)
        val decoded = NotificationPreferencesStore.decodeAccounts(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun relayUrlsAndPayloadsParseProperly() {
        assertEquals("wss://relay.example.com/ws", relayWebSocketUrl("https://relay.example.com"))
        assertEquals("wss://relay.example.com/mail/ws", relayWebSocketUrl("https://relay.example.com/mail/"))
        assertEquals("wss://relay.example.com/ws", relayWebSocketUrl("wss://relay.example.com/ws"))
        assertNull(relayWebSocketUrl("http://insecure.example.com"))
        assertEquals("ws://localhost:8080/ws", relayWebSocketUrl("http://localhost:8080"))

        assertEquals(
            "https://relay.example.com/webhooks/graph",
            relayWebhookUrl("https://relay.example.com", "webhooks/graph"),
        )
        assertNull(relayWebhookUrl("http://insecure.example.com", "webhooks/graph"))

        val outlookEvent = parseRelayEvent("""{"type":"mail_changed","provider":"outlook","subscriptionId":"sub-42"}""")
        assertEquals(RelayPushEvent(ProviderKind.Outlook, subscriptionId = "sub-42"), outlookEvent)

        val gmailEvent = parseRelayEvent("""{"type":"mail_changed","provider":"google","emailAddress":"me@example.com"}""")
        assertEquals(RelayPushEvent(ProviderKind.Google, emailAddress = "me@example.com"), gmailEvent)

        assertNull(parseRelayEvent("""{"type":"pong"}"""))
    }

    @Test
    fun graphClientCreatesRenewsAndDeletesSubscriptions() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody("""{"id":"sub-123","expirationDateTime":"2026-12-16T18:00:00Z"}"""),
            )
            server.enqueue(
                MockResponse().setBody("""{"id":"sub-123","expirationDateTime":"2026-12-18T18:00:00Z"}"""),
            )
            server.enqueue(MockResponse().setResponseCode(204))

            val client = GraphClient(token = { "tok" }, baseUrl = server.url("/v1.0/"))
            val created = client.createInboxSubscription("https://relay.example.com/webhooks/graph", "state-1")
            assertEquals("sub-123", created.id)
            assertTrue(created.expirationEpochMs > 0L)

            val createReq = server.takeRequest()
            assertEquals("POST", createReq.method)
            assertEquals("/v1.0/subscriptions", createReq.path)
            assertTrue(createReq.body.readUtf8().contains("me/mailFolders('Inbox')/messages"))

            val renewed = client.renewSubscription("sub-123")
            assertEquals("sub-123", renewed.id)
            assertTrue(renewed.expirationEpochMs > created.expirationEpochMs)

            val renewReq = server.takeRequest()
            assertEquals("PATCH", renewReq.method)
            assertEquals("/v1.0/subscriptions/sub-123", renewReq.path)

            client.deleteSubscription("sub-123")
            val deleteReq = server.takeRequest()
            assertEquals("DELETE", deleteReq.method)
            assertEquals("/v1.0/subscriptions/sub-123", deleteReq.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun gmailClientStartsAndStopsInboxWatch() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"historyId":"98765","expiration":"1797200000000"}"""))
            server.enqueue(MockResponse().setResponseCode(204))

            val client = GmailClient(
                token = { "tok" },
                address = { "me@example.com" },
                baseUrl = server.url("/gmail/v1/users/me/"),
            )
            val watch = client.watchInbox("projects/demo/topics/mmail")
            assertEquals("98765", watch.historyId)
            assertEquals(1797200000000L, watch.expirationEpochMs)

            val watchReq = server.takeRequest()
            assertEquals("POST", watchReq.method)
            assertEquals("/gmail/v1/users/me/watch", watchReq.path)
            assertTrue(watchReq.body.readUtf8().contains("projects/demo/topics/mmail"))

            client.stopWatch()
            val stopReq = server.takeRequest()
            assertEquals("POST", stopReq.method)
            assertEquals("/gmail/v1/users/me/stop", stopReq.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun easClientPingsInboxWithWbxmlCodePage13() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val folderSyncResponse = EasWbxml.encode(
                eas(
                    "7:FolderSync",
                    eas("7:Status", "1"),
                    eas("7:SyncKey", "1"),
                    eas(
                        "7:Changes",
                        eas(
                            "7:Add",
                            eas("7:ServerId", "inbox-1"),
                            eas("7:ParentId", "0"),
                            eas("7:DisplayName", "Inbox"),
                            eas("7:Type", "2"),
                        ),
                    ),
                ),
            )
            val pingResponse = EasWbxml.encode(
                eas(
                    "13:Ping",
                    eas("13:Status", "2"),
                    eas("13:Folders", eas("13:Folder", "inbox-1")),
                ),
            )
            server.enqueue(MockResponse().setBody(Buffer().write(folderSyncResponse)))
            server.enqueue(MockResponse().setBody(Buffer().write(pingResponse)))

            val client = EasClient(
                credentials = EasCredentials("https://mail.example.com", "alice", "secret", "alice@example.com"),
                deviceId = "device123",
                endpoint = server.url("/Microsoft-Server-ActiveSync"),
            )
            val result = client.pingInbox(heartbeatSeconds = 300)
            assertTrue(result.hasChanges)
            assertEquals(2, result.status)
            assertEquals(listOf("inbox-1"), result.changedFolderIds)

            server.takeRequest() // FolderSync
            val pingReq = server.takeRequest()
            assertTrue(pingReq.path.orEmpty().contains("Cmd=Ping"))
            val decodedRequest = EasWbxml.decode(pingReq.body.readByteArray())
            assertEquals("13:Ping", decodedRequest.tag)
            assertEquals("300", decodedRequest.value("13:HeartbeatInterval"))
            assertEquals("inbox-1", decodedRequest.child("13:Folders")?.child("13:Folder")?.value("13:Id"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun relayEventsOnlyReachTheAccountTheyBelongTo() {
        val outlook = MailAccount("Outlook:a", "a@example.com", ProviderKind.Outlook)
        val google = MailAccount("Google:b", "b@example.com", ProviderKind.Google)
        val accounts = RelayAccounts(mapOf("sub-1" to outlook), mapOf("b@example.com" to google))
        assertEquals(outlook, accounts.find(RelayPushEvent(ProviderKind.Outlook, subscriptionId = "sub-1")))
        assertEquals(google, accounts.find(RelayPushEvent(ProviderKind.Google, emailAddress = "B@Example.com")))
        assertNull(accounts.find(RelayPushEvent(ProviderKind.Outlook, subscriptionId = "unknown")))
        assertNull(accounts.find(RelayPushEvent(ProviderKind.Outlook)))
        assertNull(accounts.find(RelayPushEvent(ProviderKind.Google, emailAddress = "other@example.com")))
        assertEquals(RelayRegistration(setOf("sub-1"), setOf("b@example.com")), accounts.registration)
    }

    @Test
    fun aConnectionThatIsDownIsNotHiddenByTheOthers() {
        assertEquals(PushConnectionState.Disabled, emptyMap<String, PushConnectionState>().combined())
        assertEquals(PushConnectionState.Connected, mapOf("a" to PushConnectionState.Connected).combined())
        assertEquals(PushConnectionState.Connecting, mapOf("a" to PushConnectionState.Connected, "relay" to PushConnectionState.Connecting).combined())
        assertEquals(PushConnectionState.Fallback, mapOf("a" to PushConnectionState.Fallback, "relay" to PushConnectionState.Connected).combined())
    }

    @Test
    fun pingErrorsAreRetriedAtOnceOnlyWithADifferentHeartbeat() {
        assertTrue(EasPingResult(1).succeeded)
        assertTrue(EasPingResult(2).succeeded)
        assertFalse(EasPingResult(7).succeeded)
        assertFalse(EasPingResult(8).succeeded)
        assertEquals(300, EasPingResult(5, suggestedHeartbeatSeconds = 300).adjustedHeartbeat(480))
        assertNull(EasPingResult(5, suggestedHeartbeatSeconds = 300).adjustedHeartbeat(300))
        assertNull(EasPingResult(5, suggestedHeartbeatSeconds = 10).adjustedHeartbeat(60))
    }
}
