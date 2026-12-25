package it.maicol07.mmail.data

import android.util.Log
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class RelayPushEvent(
    val provider: ProviderKind,
    val subscriptionId: String? = null,
    val emailAddress: String? = null,
)

data class RelayRegistration(
    val subscriptionIds: Set<String> = emptySet(),
    val gmailAddresses: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = subscriptionIds.isEmpty() && gmailAddresses.isEmpty()
}

/** Accounts with an active subscription, by Graph subscription ID and by lowercase Gmail address. */
data class RelayAccounts(
    val subscriptions: Map<String, MailAccount> = emptyMap(),
    val gmailAddresses: Map<String, MailAccount> = emptyMap(),
) {
    val registration: RelayRegistration get() = RelayRegistration(subscriptions.keys, gmailAddresses.keys)

    /** The account an event belongs to, or null when it is not one of these. */
    fun find(event: RelayPushEvent): MailAccount? = when (event.provider) {
        ProviderKind.Outlook -> subscriptions[event.subscriptionId]
        ProviderKind.Google -> gmailAddresses[event.emailAddress?.lowercase()]
        ProviderKind.ExchangeActiveSync, ProviderKind.Imap -> null
    }
}

/** Normalizes a self-hosted relay base URL (https://...) into its WebSocket endpoint (wss://.../ws). */
fun relayWebSocketUrl(baseUrl: String): String? {
    val trimmed = baseUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    val httpNormalized = when {
        trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
        trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
        else -> trimmed
    }
    val parsed = httpNormalized.toHttpUrlOrNull() ?: return null
    val isLocal = parsed.host == "localhost" || parsed.host == "127.0.0.1"
    if (!parsed.isHttps && !isLocal) return null
    val wsScheme = if (parsed.isHttps) "wss" else "ws"
    val path = parsed.encodedPath.trimEnd('/')
    val wsPath = if (path.endsWith("/ws")) path else "$path/ws"
    val portPart = if ((parsed.isHttps && parsed.port == 443) || (!parsed.isHttps && parsed.port == 80)) "" else ":${parsed.port}"
    return "$wsScheme://${parsed.host}$portPart$wsPath"
}

/** Normalizes a self-hosted relay base URL into a public HTTPS webhook endpoint (e.g. /webhooks/graph). */
fun relayWebhookUrl(baseUrl: String, path: String): String? {
    val trimmed = baseUrl.trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    val httpNormalized = when {
        trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
        trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
        else -> trimmed
    }
    val parsed = httpNormalized.toHttpUrlOrNull() ?: return null
    if (!parsed.isHttps) return null
    val cleanPath = path.trimStart('/')
    val basePath = parsed.encodedPath.trimEnd('/').removeSuffix("/ws")
    val portPart = if (parsed.port == 443) "" else ":${parsed.port}"
    return "https://${parsed.host}$portPart$basePath/$cleanPath"
}

internal fun parseRelayEvent(text: String): RelayPushEvent? {
    return try {
        val json = JSONObject(text)
        if (json.optString("type") != "mail_changed") return null
        val provider = when (json.optString("provider").lowercase()) {
            "outlook", "graph" -> ProviderKind.Outlook
            "google", "gmail" -> ProviderKind.Google
            else -> return null
        }
        val subId = json.optString("subscriptionId").takeIf { it.isNotBlank() }
        val email = json.optString("emailAddress").takeIf { it.isNotBlank() }
        RelayPushEvent(provider = provider, subscriptionId = subId, emailAddress = email)
    } catch (_: JSONException) {
        null
    }
}

internal fun encodeRelayRegistration(registration: RelayRegistration): String = JSONObject()
    .put("type", "register")
    .put("subscriptions", JSONArray(registration.subscriptionIds.sorted()))
    .put("gmailAddresses", JSONArray(registration.gmailAddresses.sorted()))
    .toString()

/**
 * WebSocket client for a self-hosted Wino-style push relay.
 * Shares OkHttp's connection pool via [mailHttpClient.newBuilder].
 */
class PushRelayClient(
    private val onEvent: (RelayPushEvent) -> Unit,
    private val onStateChange: (PushConnectionState) -> Unit,
    private val onClosedOrFailed: () -> Unit = {},
) {
    private val transport = mailHttpClient.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var currentRegistration: RelayRegistration = RelayRegistration()

    @Volatile
    private var intentionallyClosed: Boolean = false

    /** Registers what was last passed to [updateRegistration]. */
    fun connect(relayUrl: String, token: String): Boolean {
        disconnect()
        val wsUrl = relayWebSocketUrl(relayUrl) ?: run {
            onStateChange(PushConnectionState.Fallback)
            return false
        }
        intentionallyClosed = false
        onStateChange(PushConnectionState.Connecting)
        val request = Request.Builder().url(wsUrl).apply {
            if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}")
        }.build()
        socket = transport.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d("MMail", "operation=relayConnect state=connected")
                onStateChange(PushConnectionState.Connected)
                if (!currentRegistration.isEmpty) {
                    webSocket.send(encodeRelayRegistration(currentRegistration))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseRelayEvent(text)?.let(onEvent)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!intentionallyClosed) {
                    Log.w("MMail", "operation=relayConnect state=closed code=$code")
                    onStateChange(PushConnectionState.Fallback)
                    onClosedOrFailed()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!intentionallyClosed) {
                    Log.w("MMail", "operation=relayConnect state=failed cause=${t.javaClass.simpleName}")
                    onStateChange(PushConnectionState.Fallback)
                    onClosedOrFailed()
                }
            }
        })
        return true
    }

    fun updateRegistration(registration: RelayRegistration) {
        currentRegistration = registration
        if (!registration.isEmpty) {
            socket?.send(encodeRelayRegistration(registration))
        }
    }

    fun disconnect() {
        intentionallyClosed = true
        socket?.close(1000, "stopped")
        socket = null
    }
}
