package it.maicol07.mmail.data

import java.nio.charset.Charset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Base64
import java.io.UnsupportedEncodingException
import javax.mail.internet.MimeUtility
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup

internal class GmailClient(
    private val token: suspend () -> String,
    private val address: () -> String,
    private val baseUrl: HttpUrl = "https://gmail.googleapis.com/gmail/v1/users/me/".toHttpUrl(),
) {
    private val http = MailHttp()
    private val requests = Semaphore(6)
    private val systemLabels = mapOf(Folder.Inbox to "INBOX", Folder.Sent to "SENT", Folder.Trash to "TRASH", Folder.Junk to "SPAM")
    private suspend fun request(method: String, path: List<String>, query: Map<String, String> = emptyMap(), body: JSONObject? = null): JSONObject {
        val url = baseUrl.newBuilder().apply { path.forEach { addPathSegment(it) }; query.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
        val bearer = token()
        val bytes = requests.withPermit {
            http.execute(Request.Builder().url(url).header("Authorization", "Bearer $bearer")
                .method(method, if (method == "GET") null else (body ?: JSONObject()).toString().toRequestBody("application/json".toMediaType())).build(), path.last() == "send")
        }
        try { return JSONObject(bytes.toString(Charsets.UTF_8)) }
        catch (exception: JSONException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
    }

    suspend fun profile(): String = json { request("GET", listOf("profile")).getString("emailAddress") }
    suspend fun loadFolders(): List<AccountFolder> = json {
        val values = request("GET", listOf("labels")).getJSONArray("labels")
        val result = mutableListOf<AccountFolder>()
        for (i in 0 until values.length()) {
            val value = values.getJSONObject(i)
            val id = value.getString("id")
            val folder = systemLabels.entries.find { it.value == id }?.key ?: if (value.getString("type") == "user") Folder(id) else continue
            val detail = request("GET", listOf("labels", id))
            result.add(AccountFolder(folder, value.getString("name"), unreadCount = detail.getInt("messagesUnread")))
        }
        result.add(AccountFolder(Folder.Archive, "Archive"))
        result
    }

    suspend fun loadMailbox(): MailboxState {
        return page(MailboxState(), Folder.Inbox, null)
    }
    suspend fun loadFolder(state: MailboxState, folder: Folder): MailboxState =
        if (folder == Folder.Starred || folder in state.loadedFolders) state else page(state, folder, null)
    suspend fun loadMore(state: MailboxState, folder: Folder): MailboxState {
        val source = if (folder == Folder.Starred) state.nextPages.keys.firstOrNull { it != Folder.Trash } ?: return state else folder
        return page(state, source, state.nextPages[source] ?: return state)
    }
    private suspend fun page(state: MailboxState, folder: Folder, cursor: String?): MailboxState = json {
        val query = mutableMapOf("maxResults" to "100", "includeSpamTrash" to "true")
        if (folder == Folder.Archive) query["q"] = "-in:inbox -in:trash -in:spam"
        else query["labelIds"] = systemLabels[folder] ?: folder.id
        cursor?.let { query["pageToken"] = it }
        val page = request("GET", listOf("messages"), query)
        val values = page.optJSONArray("messages") ?: JSONArray()
        val messages = coroutineScope {
            (0 until values.length()).map { i -> async {
                val id = values.getJSONObject(i).getString("id")
                val value = request("GET", listOf("messages", id), mapOf("format" to "full"))
                if (value.getString("id") != id) throw MailProviderException(MailFailure.InvalidResponse)
                decode(value)
            } }.awaitAll()
        }
        val next = page.optString("nextPageToken").takeIf { it.isNotBlank() }
        if (next != null && next == cursor) throw MailProviderException(MailFailure.InvalidResponse)
        state.copy(messages = (state.messages + messages).distinctBy { it.id }, loadedFolders = state.loadedFolders + folder,
            nextPages = (state.nextPages - folder).let { if (next == null) it else it + (folder to next) })
    }

    suspend fun loadMessage(mail: Mail): Mail = json { decode(request("GET", listOf("messages", mail.id), mapOf("format" to "full"))) }
    suspend fun markRead(id: String) { modify(id, emptyList(), listOf("UNREAD")) }
    suspend fun setStarred(id: String, starred: Boolean) { modify(id, if (starred) listOf("STARRED") else emptyList(), if (starred) emptyList() else listOf("STARRED")) }
    suspend fun move(id: String, destination: Folder) {
        val add = if (destination == Folder.Archive) emptyList() else listOf(systemLabels[destination] ?: destination.id)
        modify(id, add, listOf("INBOX", "TRASH", "SPAM").filterNot { it in add })
    }
    private suspend fun modify(id: String, add: List<String>, remove: List<String>) {
        request("POST", listOf("messages", id, "modify"), body = JSONObject().put("addLabelIds", JSONArray(add)).put("removeLabelIds", JSONArray(remove)))
    }
    suspend fun send(recipient: String, subject: String, body: String, replyTo: String?) = json {
        val original = replyTo?.let { request("GET", listOf("messages", it), mapOf("format" to "metadata")) }
        val messageId = original?.getJSONObject("payload")?.let { header(it, "Message-ID") }?.takeIf { it.isNotBlank() }
        val mime = outgoingMime(address(), recipient, subject, body, messageId)
        val value = JSONObject().put("raw", Base64.getUrlEncoder().withoutPadding().encodeToString(mime))
        original?.let { value.put("threadId", it.getString("threadId")) }
        try {
            val sent = request("POST", listOf("messages", "send"), body = value)
            if (sent.optString("id").isBlank()) throw MailProviderException(MailFailure.SendUncertain)
        } catch (exception: MailProviderException) {
            if (exception.failure == MailFailure.InvalidResponse) throw MailProviderException(MailFailure.SendUncertain, exception)
            throw exception
        }
        Unit
    }

    internal fun decode(value: JSONObject): Mail = json {
        val labels = value.getJSONArray("labelIds").let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
        val folder = when {
            "TRASH" in labels -> Folder.Trash
            "SPAM" in labels -> Folder.Junk
            "INBOX" in labels -> Folder.Inbox
            "SENT" in labels -> Folder.Sent
            else -> Folder.Archive
        }
        val payload = value.getJSONObject("payload")
        val (sender, address) = senderAddress(header(payload, "From"))
        var plain: String? = null
        var html: String? = null
        var attachment = false
        fun body(part: JSONObject, depth: Int) {
            if (depth > 64) throw MailProviderException(MailFailure.InvalidResponse)
            if (part.optString("filename").isNotEmpty()) { attachment = true; return }
            val type = part.getString("mimeType")
            val data = part.getJSONObject("body").optString("data")
            if (data.isNotEmpty() && type in setOf("text/plain", "text/html")) {
                val charsetName = Regex("charset=[\"']?([^;\"'\\s]+)", RegexOption.IGNORE_CASE).find(header(part, "Content-Type"))?.groupValues?.get(1) ?: "UTF-8"
                val text = Base64.getUrlDecoder().decode(data).toString(Charset.forName(charsetName))
                if (type == "text/plain" && plain == null) plain = text
                if (type == "text/html" && html == null) html = text
            }
            part.optJSONArray("parts")?.let { parts -> for (i in 0 until parts.length()) body(parts.getJSONObject(i), depth + 1) }
        }
        body(payload, 0)
        val memberships = labels.map { label -> systemLabels.entries.find { it.value == label }?.key ?: Folder(label) }.toSet() + folder +
            if (labels.none { it in setOf("INBOX", "TRASH", "SPAM") }) setOf(Folder.Archive) else emptySet()
        Mail(value.getString("id"), sender, address, MimeUtility.decodeText(header(payload, "Subject")), plain ?: html?.let { Jsoup.parse(it).wholeText() } ?: value.optString("snippet"),
            Instant.ofEpochMilli(value.getString("internalDate").toLong()).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)),
            folder, "UNREAD" in labels, "STARRED" in labels, attachment, header(payload, "To"),
            "https://mail.google.com/mail/u/0/#all/${value.getString("id")}", html, memberships)
    }
    private fun header(payload: JSONObject, name: String): String {
        val headers = payload.optJSONArray("headers") ?: return ""
        for (i in 0 until headers.length()) { val h = headers.getJSONObject(i); if (h.getString("name").equals(name, true)) return h.getString("value") }
        return ""
    }
    private inline fun <T> json(block: () -> T): T = try { block() }
    catch (exception: JSONException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
    catch (exception: IllegalArgumentException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
    catch (exception: UnsupportedEncodingException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
}
