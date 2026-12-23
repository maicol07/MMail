package it.maicol07.mmail.data

import java.nio.charset.Charset
import java.util.Base64
import java.io.UnsupportedEncodingException
import java.io.File
import javax.mail.internet.MimeUtility
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup

data class GmailWatch(val historyId: String, val expirationEpochMs: Long)

/** Maximum upload size of drafts.send in Gmail's API discovery document; it applies to the encoded message. */
internal const val GMAIL_MESSAGE_LIMIT = 36_700_160L

/** Beyond this many changes a sync reloads the Inbox: each summary costs 20 of the 6,000 quota units a user has per minute. */
private const val SYNC_CHANGE_LIMIT = 200

internal class GmailClient(
    private val token: suspend () -> String,
    private val address: () -> String,
    private val baseUrl: HttpUrl = "https://gmail.googleapis.com/gmail/v1/users/me/".toHttpUrl(),
) {
    private val http = MailHttp
    private val requests = Semaphore(6)
    private val systemLabels = mapOf(Folder.Inbox to "INBOX", Folder.Sent to "SENT", Folder.Drafts to "DRAFT", Folder.Trash to "TRASH", Folder.Junk to "SPAM")
    private val metadataFields = run {
        var fields = "partId,filename,mimeType,headers,body(attachmentId,size)"
        // ponytail: 12 nested multiparts cover real mail; deeper parts are omitted rather than inflating every request URL.
        repeat(12) { fields = "partId,filename,mimeType,headers,body(attachmentId,size),parts($fields)" }
        "id,threadId,internalDate,labelIds,snippet,payload($fields)"
    }
    private suspend fun metadata(id: String): JSONObject = request("GET", listOf("messages", id), mapOf("format" to "full", "fields" to metadataFields))

    /**
     * Fetches a list summary for a third of the quota of the full format, which would spend a whole minute's quota on one page.
     * It has no MIME parts, so attachments are inferred from the content type until the message is opened.
     */
    private suspend fun summary(id: String): Mail {
        val value = request("GET", listOf("messages", id), mapOf("format" to "metadata", "fields" to "id,threadId,internalDate,labelIds,snippet,payload/headers"),
            metadataHeaders = listOf("From", "To", "Cc", "Bcc", "Subject", "Content-Type"))
        if (value.getString("id") != id) throw MailProviderException(MailFailure.InvalidResponse)
        return decode(value).copy(hasAttachments = header(value.getJSONObject("payload"), "Content-Type").trim().startsWith("multipart/mixed", ignoreCase = true))
    }
    private suspend fun request(method: String, path: List<String>, query: Map<String, String> = emptyMap(), body: JSONObject? = null,
        metadataHeaders: List<String> = emptyList()): JSONObject {
        val url = baseUrl.newBuilder().apply {
            path.forEach { addPathSegment(it) }
            query.forEach { (key, value) -> addQueryParameter(key, value) }
            metadataHeaders.forEach { addQueryParameter("metadataHeaders", it) }
        }.build()
        val bearer = token()
        val bytes = requests.withPermit {
            http.execute(Request.Builder().url(url).header("Authorization", "Bearer $bearer")
                .method(method, if (method == "GET" || method == "DELETE") null else (body ?: JSONObject()).toString().toRequestBody("application/json".toMediaType())).build(), path.last() == "send")
        }
        return decodeObject(bytes)
    }

    /** DELETE answers with an empty body. */
    private fun decodeObject(bytes: ByteArray): JSONObject {
        try { return bytes.toString(Charsets.UTF_8).let { if (it.isBlank()) JSONObject() else JSONObject(it) } }
        catch (exception: JSONException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
    }

    suspend fun profile(): String = json { request("GET", listOf("profile")).getString("emailAddress") }
    suspend fun loadFolders(): List<AccountFolder> = json {
        val values = request("GET", listOf("labels")).getJSONArray("labels")
        val result = coroutineScope {
            (0 until values.length()).mapNotNull { i ->
                val value = values.getJSONObject(i)
                val id = value.getString("id")
                val folder = systemLabels.entries.find { it.value == id }?.key ?: if (value.getString("type") == "user") Folder(id) else return@mapNotNull null
                async { AccountFolder(folder, value.getString("name"), unreadCount = json { request("GET", listOf("labels", id)).getInt("messagesUnread") }) }
            }.awaitAll()
        }
        result + AccountFolder(Folder.Archive, "Archive")
    }

    /** Reads the history ID before listing so changes made during the listing are replayed by the next sync. */
    suspend fun loadMailbox(): MailboxState {
        val history = json { request("GET", listOf("profile")).getString("historyId") }
        return page(MailboxState(mailboxSyncCursor = history), Folder.Inbox, null)
    }

    /** Replays mailbox history and refetches every changed message; an expired history ID or too many changes reload the Inbox. */
    suspend fun sync(state: MailboxState): MailboxState = json {
        val start = state.mailboxSyncCursor ?: return@json loadMailbox()
        val changed = linkedSetOf<String>()
        val deleted = mutableSetOf<String>()
        var cursor: String? = null
        var latest = start
        try {
            do {
                val page = request("GET", listOf("history"), mapOf("startHistoryId" to start, "maxResults" to "500") + listOfNotNull(cursor?.let { "pageToken" to it }))
                val records = page.optJSONArray("history") ?: JSONArray()
                for (i in 0 until records.length()) {
                    val record = records.getJSONObject(i)
                    for (key in listOf("messagesAdded", "labelsAdded", "labelsRemoved", "messagesDeleted")) {
                        val entries = record.optJSONArray(key) ?: continue
                        for (j in 0 until entries.length()) {
                            val id = entries.getJSONObject(j).getJSONObject("message").getString("id")
                            if (key == "messagesDeleted") { deleted.add(id); changed.remove(id) } else if (id !in deleted) changed.add(id)
                        }
                    }
                }
                latest = page.getString("historyId")
                val next = page.optString("nextPageToken").takeIf { it.isNotBlank() }
                if (next != null && next == cursor) throw MailProviderException(MailFailure.InvalidResponse)
                cursor = next
            } while (cursor != null && changed.size + deleted.size <= SYNC_CHANGE_LIMIT)
        } catch (exception: MailProviderException) {
            if ((exception.cause as? MailHttpException)?.statusCode != 404) throw exception
            return@json loadMailbox()
        }
        if (changed.size + deleted.size > SYNC_CHANGE_LIMIT) return@json loadMailbox()
        val known = state.messages.associateBy { it.id }
        val updates = coroutineScope {
            changed.map { id -> async {
                // Gmail messages are immutable, so an attachment flag corrected by opening the message stays valid.
                try { summary(id).let { mail -> known[id]?.let { mail.copy(hasAttachments = it.hasAttachments) } ?: mail } }
                // Deleted after the change was recorded.
                catch (exception: MailProviderException) { if ((exception.cause as? MailHttpException)?.statusCode == 404) null else throw exception }
            } }.awaitAll()
        }
        val gone = deleted + changed.filterIndexed { index, _ -> updates[index] == null }
        state.withChanges(updates.filterNotNull()) { it.id in gone }.copy(mailboxSyncCursor = latest)
    }
    suspend fun loadFolder(state: MailboxState, folder: Folder): MailboxState =
        if (folder == Folder.Starred || folder in state.loadedFolders) state else page(state, folder, null)
    suspend fun loadMore(state: MailboxState, folder: Folder): MailboxState {
        val source = if (folder == Folder.Starred) state.nextPages.keys.firstOrNull { it != Folder.Trash } ?: return state else folder
        return page(state, source, state.nextPages[source] ?: return state)
    }
    private suspend fun page(state: MailboxState, folder: Folder, cursor: String?): MailboxState {
        val (messages, next) = fetchPage(folder, null, cursor)
        return state.copy(messages = (state.messages + messages).distinctBy { it.id }, loadedFolders = state.loadedFolders + folder,
            nextPages = (state.nextPages - folder).let { if (next == null) it else it + (folder to next) })
    }

    suspend fun search(state: MailboxState, folder: Folder, terms: String, cursor: String?): MailboxState {
        val (messages, next) = fetchPage(folder, terms, cursor)
        return state.withSearchResults(folder, terms, messages, next)
    }

    /** Lists one page of [folder], optionally narrowed by Gmail search [terms], and returns its messages and page token. */
    private suspend fun fetchPage(folder: Folder, terms: String?, cursor: String?): Pair<List<Mail>, String?> = json {
        val query = mutableMapOf("maxResults" to "100", "includeSpamTrash" to "true")
        val filters = listOfNotNull("-in:inbox -in:trash -in:spam -in:drafts".takeIf { folder == Folder.Archive }, terms?.let { "($it)" })
        if (filters.isNotEmpty()) query["q"] = filters.joinToString(" ")
        if (folder != Folder.Archive) query["labelIds"] = systemLabels[folder] ?: folder.id
        cursor?.let { query["pageToken"] = it }
        val page = request("GET", listOf("messages"), query)
        val values = page.optJSONArray("messages") ?: JSONArray()
        val messages = coroutineScope {
            (0 until values.length()).map { i -> async {
                summary(values.getJSONObject(i).getString("id"))
            } }.awaitAll()
        }
        val next = page.optString("nextPageToken").takeIf { it.isNotBlank() }
        if (next != null && next == cursor) throw MailProviderException(MailFailure.InvalidResponse)
        messages to next
    }

    suspend fun loadMessage(mail: Mail): Mail = json {
        val value = metadata(mail.id)
        if (value.getString("id") != mail.id) throw MailProviderException(MailFailure.InvalidResponse)
        val excluded = attachmentParts(value).map { "${it.second}/body/data" }.toSet()
        val url = baseUrl.newBuilder().addPathSegment("messages").addPathSegment(mail.id).addQueryParameter("format", "full").build()
        val bearer = token()
        val full = requests.withPermit {
            http.stream(Request.Builder().url(url).header("Authorization", "Bearer $bearer").build()) { input -> readGmailMessage(input, excluded) }
        }
        if (full.getString("id") != mail.id) throw MailProviderException(MailFailure.InvalidResponse)
        decode(full)
    }

    suspend fun loadAttachments(mail: Mail): List<MailAttachment> = json {
        attachmentParts(mail).map { (part, _) ->
            val type = part.getString("mimeType")
            MailAttachment(part.getString("partId"), part.optString("filename").ifEmpty { "image.${type.substringAfter('/').substringBefore('+')}" }, type,
                size = part.getJSONObject("body").getLong("size"), contentId = contentId(header(part, "Content-ID")))
        }
    }

    private suspend fun attachmentParts(mail: Mail): List<Pair<JSONObject, String>> = json {
        val message = metadata(mail.id)
        if (message.getString("id") != mail.id) throw MailProviderException(MailFailure.InvalidResponse)
        attachmentParts(message)
    }

    private fun attachmentParts(message: JSONObject): List<Pair<JSONObject, String>> = json {
        val result = mutableListOf<Pair<JSONObject, String>>()
        fun visit(part: JSONObject, depth: Int, path: String) {
            if (depth > 64) throw MailProviderException(MailFailure.InvalidResponse)
            // Images shown in the HTML body may have no file name.
            val inlineImage = part.optString("mimeType").startsWith("image/", ignoreCase = true) && header(part, "Content-ID").isNotBlank()
            if (part.optString("filename").isNotEmpty() || inlineImage) result.add(part to path)
            else part.optJSONArray("parts")?.let { parts -> for (i in 0 until parts.length()) visit(parts.getJSONObject(i), depth + 1, "$path/parts/$i") }
        }
        visit(message.getJSONObject("payload"), 0, "/payload")
        result
    }

    suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File): Unit = json {
        val (part, pointer) = attachmentParts(mail).find { it.first.getString("partId") == attachment.id }
            ?: throw MailProviderException(MailFailure.InvalidResponse)
        val body = part.getJSONObject("body")
        val external = body.optString("attachmentId").takeIf { it.isNotEmpty() }
        val url = baseUrl.newBuilder().addPathSegment("messages").addPathSegment(mail.id).apply {
            if (external != null) addPathSegment("attachments").addPathSegment(external)
            else addQueryParameter("format", "full")
        }.build()
        val bearer = token()
        requests.withPermit {
            http.stream(Request.Builder().url(url).header("Authorization", "Bearer $bearer").build()) { input ->
                streamGmailAttachment(input, if (external != null) "/data" else "$pointer/body/data", destination)
            }
        }
        if (destination.length() != body.getLong("size")) throw MailProviderException(MailFailure.InvalidResponse)
    }
    suspend fun setRead(id: String, read: Boolean) { modify(id, if (read) emptyList() else listOf("UNREAD"), if (read) listOf("UNREAD") else emptyList()) }
    suspend fun setStarred(id: String, starred: Boolean) { modify(id, if (starred) listOf("STARRED") else emptyList(), if (starred) emptyList() else listOf("STARRED")) }
    suspend fun move(id: String, destination: Folder) {
        val add = if (destination == Folder.Archive) emptyList() else listOf(systemLabels[destination] ?: destination.id)
        modify(id, add, listOf("INBOX", "TRASH", "SPAM").filterNot { it in add })
    }
    private suspend fun modify(id: String, add: List<String>, remove: List<String>) {
        request("POST", listOf("messages", id, "modify"), body = JSONObject().put("addLabelIds", JSONArray(add)).put("removeLabelIds", JSONArray(remove)))
    }
    suspend fun send(draft: Draft) = json {
        val original = draft.source?.let { request("GET", listOf("messages", it.id), mapOf("format" to "metadata")) }
        val messageId = original?.getJSONObject("payload")?.let { header(it, "Message-ID") }?.takeIf { it.isNotBlank() }
        val mime = outgoingMime(address(), draft, messageId)
        val value = JSONObject().put("raw", Base64.getUrlEncoder().withoutPadding().encodeToString(mime))
        original?.let { value.put("threadId", it.getString("threadId")) }
        sendRequest(listOf("messages", "send"), value)
    }

    /** Creates or replaces a draft; returns its draft ID, which differs from its message ID. */
    suspend fun saveDraft(id: String?, draft: Draft): String = json {
        val saved = request(if (id == null) "POST" else "PUT", listOfNotNull("drafts", id), body = draftResource(id, draft))
        saved.optString("id").ifBlank { throw MailProviderException(MailFailure.InvalidResponse) }
    }

    /** Sends draft [id] with the content of [draft]; Gmail removes it from Drafts. */
    suspend fun sendDraft(id: String, draft: Draft) = sendRequest(listOf("drafts", "send"), draftResource(id, draft))

    /** Sends draft [id] with [draft], its attachments and those of a forwarded message through a streamed media upload. */
    suspend fun sendDraft(id: String, draft: Draft, staged: StagedAttachments) = json {
        val (threadId, reference) = draftThread(id, draft)
        val mime = File(staged.directory, "message.eml")
        outgoingMime(address(), draft, reference.ifBlank { null }, staged.files + forwardedFiles(draft, staged.directory), mime)
        if (mime.length() > GMAIL_MESSAGE_LIMIT) throw MailProviderException(MailFailure.AttachmentTooLarge)
        val metadata = JSONObject().put("id", id)
        if (threadId.isNotBlank()) metadata.put("message", JSONObject().put("threadId", threadId))
        val url = baseUrl.newBuilder().encodedPath("/upload${baseUrl.encodedPath}").addPathSegments("drafts/send")
            .addQueryParameter("uploadType", "multipart").build()
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(mime.asRequestBody("message/rfc822".toMediaType())).build()
        val bearer = token()
        confirmSent {
            decodeObject(requests.withPermit {
                http.upload(Request.Builder().url(url).header("Authorization", "Bearer $bearer").post(body).build(), sending = true)
            })
        }
    }

    /** Gmail has no forward operation, so the original attachments are downloaded into [directory] and sent again. */
    private suspend fun forwardedFiles(draft: Draft, directory: File): List<OutgoingFile> {
        val source = draft.source?.takeIf { it.kind == DraftKind.Forward } ?: return emptyList()
        val original = Mail(source.id, sender = "", address = "", subject = "", body = "")
        val attachments = loadAttachments(original)
        if (attachments.sumOf { it.size ?: 0 } > GMAIL_MESSAGE_LIMIT) throw MailProviderException(MailFailure.AttachmentTooLarge)
        return attachments.mapIndexed { index, attachment ->
            val file = File(directory, "forwarded-$index")
            downloadAttachment(original, attachment, file)
            OutgoingFile(attachment.name, attachment.contentType, file)
        }
    }

    suspend fun deleteDraft(id: String) { request("DELETE", listOf("drafts", id)) }

    /**
     * Finds the draft containing [mail] by its Message-ID; Gmail lists drafts by draft ID only.
     * Search indexing can lag behind recent drafts, so a miss falls back to scanning every draft.
     */
    suspend fun draftId(mail: Mail): String = json {
        val messageId = header(metadata(mail.id).getJSONObject("payload"), "Message-ID")
        if (messageId.isNotBlank()) findDraft(mail, mapOf("q" to "rfc822msgid:$messageId"))?.let { return@json it }
        findDraft(mail, emptyMap()) ?: throw MailProviderException(MailFailure.Rejected)
    }

    private suspend fun findDraft(mail: Mail, query: Map<String, String>): String? = json {
        var cursor: String? = null
        do {
            val page = request("GET", listOf("drafts"), query + ("maxResults" to "500") + listOfNotNull(cursor?.let { "pageToken" to it }))
            val drafts = page.optJSONArray("drafts") ?: JSONArray()
            for (i in 0 until drafts.length()) {
                val draft = drafts.getJSONObject(i)
                if (draft.getJSONObject("message").getString("id") == mail.id) return@json draft.getString("id")
            }
            val next = page.optString("nextPageToken").takeIf { it.isNotBlank() }
            if (next != null && next == cursor) throw MailProviderException(MailFailure.InvalidResponse)
            cursor = next
        } while (cursor != null)
        null
    }

    /** Keeps a reply's or forward's thread and Message-ID reference from the original message, or an existing draft's from the stored draft. */
    private suspend fun draftThread(id: String?, draft: Draft): Pair<String, String> = json {
        when {
            draft.source != null -> request("GET", listOf("messages", draft.source.id), mapOf("format" to "metadata"))
                .let { it.getString("threadId") to header(it.getJSONObject("payload"), "Message-ID") }
            id != null -> request("GET", listOf("drafts", id), mapOf("format" to "metadata")).getJSONObject("message")
                .let { it.optString("threadId") to header(it.getJSONObject("payload"), "In-Reply-To") }
            else -> "" to ""
        }
    }

    private suspend fun draftResource(id: String?, draft: Draft): JSONObject = json {
        val (threadId, reference) = draftThread(id, draft)
        val mime = draftMime(address(), draft, reference.ifBlank { null })
        val message = JSONObject().put("raw", Base64.getUrlEncoder().withoutPadding().encodeToString(mime))
        if (threadId.isNotBlank()) message.put("threadId", threadId)
        JSONObject().put("message", message).apply { id?.let { put("id", it) } }
    }

    private suspend fun sendRequest(path: List<String>, body: JSONObject) = confirmSent { request("POST", path, body = body) }

    /** A send whose response cannot be read may still have been accepted. */
    private suspend fun confirmSent(send: suspend () -> JSONObject) {
        try {
            val sent = send()
            if (sent.optString("id").isBlank()) throw MailProviderException(MailFailure.SendUncertain)
        } catch (exception: MailProviderException) {
            if (exception.failure == MailFailure.InvalidResponse) throw MailProviderException(MailFailure.SendUncertain, exception)
            throw exception
        }
    }

    internal fun decode(value: JSONObject): Mail = json {
        val labels = value.getJSONArray("labelIds").let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
        val folder = when {
            "TRASH" in labels -> Folder.Trash
            "SPAM" in labels -> Folder.Junk
            "DRAFT" in labels -> Folder.Drafts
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
            val type = part.optString("mimeType")
            val data = part.optJSONObject("body")?.optString("data").orEmpty()
            if (data.isNotEmpty() && type in setOf("text/plain", "text/html")) {
                val charsetName = Regex("charset=[\"']?([^;\"'\\s]+)", RegexOption.IGNORE_CASE).find(header(part, "Content-Type"))?.groupValues?.get(1) ?: "UTF-8"
                val text = Base64.getUrlDecoder().decode(data).toString(charset(charsetName))
                if (type == "text/plain" && plain == null) plain = text
                if (type == "text/html" && html == null) html = text
            }
            part.optJSONArray("parts")?.let { parts -> for (i in 0 until parts.length()) body(parts.getJSONObject(i), depth + 1) }
        }
        body(payload, 0)
        val memberships = labels.map { label -> systemLabels.entries.find { it.value == label }?.key ?: Folder(label) }.toSet() + folder +
            if (labels.none { it in setOf("INBOX", "TRASH", "SPAM", "DRAFT") }) setOf(Folder.Archive) else emptySet()
        Mail(value.getString("id"), sender, address, decodedHeader(header(payload, "Subject")), plain ?: html?.let { Jsoup.parse(it).wholeText() } ?: value.optString("snippet"),
            folder, "UNREAD" in labels, "STARRED" in labels, attachment, decodedHeader(header(payload, "To")),
            "https://mail.google.com/mail/".toHttpUrl().newBuilder().addQueryParameter("authuser", address())
                .fragment("all/${value.getString("id")}").build().toString(), html, memberships,
            receivedAt = value.getString("internalDate").toLong(),
            cc = decodedHeader(header(payload, "Cc")), bcc = decodedHeader(header(payload, "Bcc")),
            conversationId = value.optString("threadId").ifBlank { null })
    }
    suspend fun watchInbox(topicName: String): GmailWatch = json {
        val response = request(
            "POST",
            listOf("watch"),
            body = JSONObject()
                .put("topicName", topicName)
                .put("labelIds", JSONArray().put("INBOX"))
                .put("labelFilterBehavior", "INCLUDE"),
        )
        val historyId = response.getString("historyId")
        val expiration = response.getString("expiration").toLong()
        GmailWatch(historyId, expiration)
    }

    suspend fun stopWatch() {
        request("POST", listOf("stop"))
    }

    /** Unknown or malformed charsets fall back to UTF-8 so one message cannot fail a whole page. */
    private fun charset(name: String): Charset = try { Charset.forName(name) } catch (_: IllegalArgumentException) { Charsets.UTF_8 }
    private fun decodedHeader(value: String): String = try { MimeUtility.decodeText(value) } catch (_: UnsupportedEncodingException) { value }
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
