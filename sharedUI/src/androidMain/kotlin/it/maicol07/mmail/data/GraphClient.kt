package it.maicol07.mmail.data

import java.io.File
import java.io.RandomAccessFile
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode

/**
 * Graph allows four concurrent requests per app and mailbox; more return 429 (MailboxConcurrency).
 * ponytail: one process-wide gate also serializes different accounts; key it by account if multi-account sync is slow.
 */
private val mailboxPermits = Semaphore(4)

private val summaryFields = listOf("id", "from", "toRecipients", "subject", "bodyPreview", "receivedDateTime", "isRead", "flag", "hasAttachments", "webLink", "conversationId")

internal const val GRAPH_ATTACHMENT_LIMIT = 150L * 1024 * 1024
/** Graph accepts smaller files in one request and requires an upload session from this size. */
private const val UPLOAD_SESSION_MINIMUM = 3L * 1024 * 1024
/** Each uploaded range must stay below 4 MB. */
private const val UPLOAD_CHUNK = 3L * 1024 * 1024

internal class GraphClient(
    private val token: suspend () -> String,
    private val baseUrl: HttpUrl = "https://graph.microsoft.com/v1.0/".toHttpUrl(),
) {
    private val http = MailHttp
    private val betaUrl = baseUrl.newBuilder("../beta/")!!.build()
    /**
     * Attachments each draft had before the first attempt to send files with it; any other is left over from a failed one.
     * ponytail: in memory, so files uploaded before the process died count as the draft's own; persist it if that matters.
     */
    private val originalAttachments = mutableMapOf<String, Set<String>>()

    suspend fun loadMailbox(): MailboxState = coroutineScope {
        val folders = listOf(Folder.Inbox, Folder.Sent, Folder.Archive, Folder.Trash, Folder.Junk)
        folders.map { folder -> async { loadPage(MailboxState(), folder, messagePage(folder)) } }.awaitAll()
            .fold(MailboxState()) { mailbox, page ->
                mailbox.copy(messages = (mailbox.messages + page.messages).distinctBy { it.id },
                    nextPages = mailbox.nextPages + page.nextPages, loadedFolders = mailbox.loadedFolders + page.loadedFolders)
            }
    }

    /** Applies each loaded folder's delta; folders without a delta link start one covering their loaded messages. */
    suspend fun sync(mailbox: MailboxState): MailboxState {
        if (mailbox.loadedFolders.isEmpty()) return loadMailbox()
        val changes = coroutineScope { (mailbox.loadedFolders - Folder.Starred).map { folder -> async { folderChanges(mailbox, folder) } }.awaitAll() }
        return changes.fold(mailbox) { state, apply -> apply(state) }
    }

    /** Fetches one folder's changes; the returned function applies them so parallel folders merge in a fixed order. */
    private suspend fun folderChanges(mailbox: MailboxState, folder: Folder): (MailboxState) -> MailboxState {
        val cursor = mailbox.syncCursors[folder]
        // ponytail: the delta covers messages received since the oldest one loaded at its start; later "load more" pages are not tracked until a resync.
        val since = mailbox.messages.filter { it.folder == folder }.mapNotNull { it.receivedAt }.minOrNull()
        val start = messages(folder, "messages/delta").apply {
            since?.let { addQueryParameter("\$filter", "receivedDateTime ge ${java.time.Instant.ofEpochMilli(it)}") }
        }.build()
        val upserts = mutableListOf<Mail>()
        val removed = mutableSetOf<String>()
        var url = if (cursor == null) start else link(cursor)
        val visited = mutableSetOf<String>()
        try {
            while (true) {
                if (!visited.add(url.toString())) throw MailProviderException(MailFailure.InvalidResponse)
                val page = request("GET", url)
                val values = page.getJSONArray("value")
                for (index in 0 until values.length()) {
                    val value = values.getJSONObject(index)
                    val id = value.getString("id")
                    when {
                        value.has("@removed") -> removed.add(id)
                        summaryFields.all(value::has) -> upserts.add(decodeMail(value, folder, value.getString("bodyPreview")))
                        // Incremental rounds can list only the changed properties, so read the whole summary.
                        else -> summary(id, folder)?.let(upserts::add) ?: removed.add(id)
                    }
                }
                if (!page.isNull("@odata.deltaLink")) {
                    val delta = page.getString("@odata.deltaLink")
                    link(delta)
                    return { state ->
                        // A baseline lists every message in range, so loaded ones it omits no longer exist in this folder.
                        val listed = upserts.mapTo(HashSet()) { it.id }
                        state.withChanges(upserts) { mail ->
                            mail.folder == folder && (mail.id in removed || cursor == null && mail.id !in listed && (since == null || (mail.receivedAt ?: Long.MIN_VALUE) >= since))
                        }.copy(syncCursors = state.syncCursors + (folder to delta))
                    }
                }
                url = link(page.getString("@odata.nextLink"))
            }
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        } catch (exception: MailProviderException) {
            if ((exception.cause as? MailHttpException)?.statusCode != 410) throw exception
            // An expired delta token resynchronizes this folder from its first page.
            val (page, next) = fetchPage(folder, messagePage(folder))
            return { state ->
                state.withChanges(page) { it.folder == folder }.copy(
                    nextPages = (state.nextPages - folder).let { if (next == null) it else it + (folder to next) },
                    syncCursors = state.syncCursors - folder,
                )
            }
        }
    }

    private fun folderUrl(id: String): HttpUrl = baseUrl.newBuilder().addPathSegments("me/mailFolders").addPathSegment(id).build()

    private fun messages(folder: Folder, path: String = "messages"): HttpUrl.Builder = folderUrl(folder.graphName).newBuilder().addPathSegments(path)
        .addQueryParameter("\$select", summaryFields.joinToString(","))

    /** Returns null when the message no longer exists. */
    private suspend fun summary(id: String, folder: Folder): Mail? = try {
        val value = request("GET", messageUrl(id).newBuilder().addQueryParameter("\$select", summaryFields.joinToString(",")).build())
        decodeMail(value, folder, value.getString("bodyPreview"))
    } catch (exception: MailProviderException) {
        if ((exception.cause as? MailHttpException)?.statusCode == 404) null else throw exception
    }

    private fun messagePage(folder: Folder): HttpUrl = messages(folder)
        .addQueryParameter("\$orderby", "receivedDateTime desc").addQueryParameter("\$top", "100").build()

    /** Graph orders `$search` results by relevance and rejects `$orderby`; the list sorts them by date. */
    suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState {
        val url = if (cursor == null) messages(folder).addQueryParameter("\$search", "\"${query.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
            .addQueryParameter("\$top", "50").build() else link(cursor)
        val (messages, next) = fetchPage(folder, url)
        return mailbox.withSearchResults(folder, query, messages, next)
    }

    private fun link(value: String): HttpUrl = try { value.toHttpUrl() } catch (exception: IllegalArgumentException) {
        throw MailProviderException(MailFailure.InvalidResponse, exception)
    }

    suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState =
        if (folder == Folder.Starred || folder in mailbox.loadedFolders) mailbox else loadPage(mailbox, folder, messagePage(folder))

    suspend fun loadFolders(): List<AccountFolder> {
        val aliases = mutableMapOf<String, Folder>()
        val result = mutableListOf<AccountFolder>()
        try {
            for (folder in Folder.entries.filter { it != Folder.Starred }) {
                val value = request("GET", folderUrl(folder.id))
                aliases[value.getString("id")] = folder
            }
            val pending = ArrayDeque<Pair<HttpUrl, Folder?>>()
            pending.add(baseUrl.newBuilder().addPathSegments("me/mailFolders").addQueryParameter("includeHiddenFolders", "true")
                .addQueryParameter("\$top", "100").build() to null)
            val visited = mutableSetOf<String>()
            val pages = mutableSetOf<String>()
            while (pending.isNotEmpty()) {
                val (url, parent) = pending.removeFirst()
                if (!pages.add(url.toString())) throw MailProviderException(MailFailure.InvalidResponse)
                val page = request("GET", url)
                val values = page.getJSONArray("value")
                for (index in 0 until values.length()) {
                    val value = values.getJSONObject(index)
                    val id = value.getString("id")
                    if (id.isBlank() || !visited.add(id)) throw MailProviderException(MailFailure.InvalidResponse)
                    val folder = aliases[id] ?: Folder(id)
                    result.add(AccountFolder(folder, value.getString("displayName"), parent, value.getInt("unreadItemCount")))
                    if (value.getInt("childFolderCount") > 0) {
                        pending.add(folderUrl(id).newBuilder().addPathSegment("childFolders")
                            .addQueryParameter("includeHiddenFolders", "true").addQueryParameter("\$top", "100").build() to folder)
                    }
                }
                if (!page.isNull("@odata.nextLink")) pending.add(page.getString("@odata.nextLink").toHttpUrl() to parent)
            }
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        } catch (exception: IllegalArgumentException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
        return result
    }

    suspend fun photo(address: String?): ByteArray? {
        val url = if (address == null) baseUrl.newBuilder().addPathSegments("me/photo/\$value").build()
        else baseUrl.newBuilder().addPathSegment("users").addPathSegment(address).addPathSegments("photo/\$value").build()
        return try {
            http.read(authorized("GET", url, null), sending = false) { body ->
                if (body.contentType()?.let { "${it.type}/${it.subtype}" } !in setOf("image/jpeg", "image/png", "image/webp")) {
                    throw MailProviderException(MailFailure.InvalidResponse)
                }
                body.byteStream().readLimited(2 * 1024 * 1024)
            }
        } catch (exception: MailProviderException) {
            // Missing photos and directory permissions are expected; initials remain visible.
            if ((exception.cause as? MailHttpException)?.statusCode in setOf(403, 404)) null else throw exception
        }
    }

    suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState {
        val source = if (folder == Folder.Starred) mailbox.nextPages.keys.firstOrNull { it != Folder.Trash } ?: return mailbox else folder
        val next = mailbox.nextPages[source] ?: return mailbox
        return loadPage(mailbox, source, link(next))
    }

    private suspend fun loadPage(mailbox: MailboxState, folder: Folder, url: HttpUrl): MailboxState {
        val (messages, next) = fetchPage(folder, url)
        return mailbox.copy(
            messages = (mailbox.messages + messages).distinctBy { it.id },
            nextPages = (mailbox.nextPages - folder).let { if (next == null) it else it + (folder to next) },
            loadedFolders = mailbox.loadedFolders + folder,
        )
    }

    /** Returns the page's summaries and its next link. */
    private suspend fun fetchPage(folder: Folder, url: HttpUrl): Pair<List<Mail>, String?> {
        val page = request("GET", url)
        try {
            val values = page.getJSONArray("value")
            val messages = (0 until values.length()).map { index ->
                val value = values.getJSONObject(index)
                decodeMail(value, folder, value.getString("bodyPreview"))
            }
            val next = if (page.isNull("@odata.nextLink")) null else page.getString("@odata.nextLink")
            if (next == url.toString()) throw MailProviderException(MailFailure.InvalidResponse)
            return messages to next
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
    }

    suspend fun loadMessage(mail: Mail): Mail {
        val value = request("GET", messageUrl(mail.id))
        try {
            val body = value.getJSONObject("body")
            if (value.getString("id") != mail.id) {
                throw MailProviderException(MailFailure.InvalidResponse)
            }
            val content = body.getString("content")
            return when (body.getString("contentType").lowercase()) {
                "text" -> decodeMail(value, mail.folder, content)
                "html" -> decodeMail(value, mail.folder, readableText(content)).copy(htmlBody = content)
                else -> throw MailProviderException(MailFailure.InvalidResponse)
            }
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
    }

    suspend fun setRead(id: String, read: Boolean) {
        request("PATCH", messageUrl(id), JSONObject().put("isRead", read))
    }

    suspend fun setStarred(id: String, starred: Boolean) {
        request("PATCH", messageUrl(id), JSONObject().put("flag", JSONObject().put("flagStatus", if (starred) "flagged" else "notFlagged")))
    }

    suspend fun move(id: String, destination: Folder) {
        request("POST", messageUrl(id).newBuilder().addPathSegment("move").build(), JSONObject().put("destinationId", destination.graphName))
    }

    suspend fun send(draft: Draft) {
        require(draft.isSendable)
        val message = draftMessage(draft.copy(subject = draft.subject.trim()))
        when (draft.source?.kind) {
            null -> request("POST", baseUrl.resolve("me/sendMail")!!, JSONObject().put("message", message).put("saveToSentItems", true), sending = true)
            DraftKind.Reply -> request("POST", messageUrl(draft.source.id).newBuilder().addPathSegment("reply").build(), JSONObject().put("message", message), sending = true)
            // Updating a draft replaces the recipients Graph derives from the original, so removed ones never receive the message.
            DraftKind.ReplyAll, DraftKind.Forward -> sendDraft(saveDraft(null, draft), draft)
        }
    }

    /** Creates (from [Draft.source] when set, including the attachments of a forwarded message) or updates a draft message; returns its ID. */
    suspend fun saveDraft(id: String?, draft: Draft): String {
        val message = draftMessage(draft)
        val saved = when {
            id != null -> request("PATCH", messageUrl(id), message)
            draft.source != null -> request("POST", messageUrl(draft.source.id).newBuilder().addPathSegment(when (draft.source.kind) {
                DraftKind.Reply -> "createReply"
                DraftKind.ReplyAll -> "createReplyAll"
                DraftKind.Forward -> "createForward"
            }).build(), JSONObject().put("message", message))
            else -> request("POST", baseUrl.resolve("me/messages")!!, message)
        }
        return saved.optString("id").ifBlank { throw MailProviderException(MailFailure.InvalidResponse) }
    }

    suspend fun sendDraft(id: String, draft: Draft, files: List<OutgoingFile> = emptyList()) {
        require(draft.isSendable)
        request("PATCH", messageUrl(id), draftMessage(draft))
        if (files.isNotEmpty() || id in originalAttachments) {
            val existing = loadAttachments(id).map { it.id }
            val original = originalAttachments.getOrPut(id) { existing.toSet() }
            existing.filterNot(original::contains).forEach { request("DELETE", attachmentsUrl(id).newBuilder().addPathSegment(it).build()) }
        }
        files.forEach { attach(id, it) }
        request("POST", messageUrl(id).newBuilder().addPathSegment("send").build(), sending = true)
        originalAttachments.remove(id)
    }

    private fun attachmentsUrl(id: String): HttpUrl = messageUrl(id).newBuilder().addPathSegment("attachments").build()

    private suspend fun attach(id: String, attachment: OutgoingFile) {
        val size = attachment.file.length()
        if (size < UPLOAD_SESSION_MINIMUM) {
            val value = JSONObject().put("@odata.type", "#microsoft.graph.fileAttachment").put("name", attachment.name)
                .put("contentType", attachment.contentType).put("contentBytes", Base64.getEncoder().encodeToString(attachment.file.readBytes()))
            mailboxPermits.withPermit { http.upload(authorized("POST", attachmentsUrl(id), value), sending = false) }
            return
        }
        val item = JSONObject().put("attachmentType", "file").put("name", attachment.name).put("contentType", attachment.contentType).put("size", size)
        val session = request("POST", attachmentsUrl(id).newBuilder().addPathSegment("createUploadSession").build(), JSONObject().put("AttachmentItem", item))
        val url = link(session.optString("uploadUrl"))
        if (url.scheme != baseUrl.scheme) throw MailProviderException(MailFailure.InvalidResponse)
        RandomAccessFile(attachment.file, "r").use { source ->
            var offset = 0L
            while (offset < size) {
                val chunk = ByteArray(minOf(UPLOAD_CHUNK, size - offset).toInt()).also(source::readFully)
                // The upload URL is preauthenticated and outside Graph: it must never receive the bearer token.
                val request = Request.Builder().url(url).header("Content-Range", "bytes $offset-${offset + chunk.size - 1}/$size")
                    .put(chunk.toRequestBody("application/octet-stream".toMediaType())).build()
                val response = mailboxPermits.withPermit { http.upload(request, sending = false) }.toString(Charsets.UTF_8)
                offset += chunk.size
                val next = nextExpectedOffset(response)
                if (next != null && (offset == size || next != offset)) throw MailProviderException(MailFailure.InvalidResponse)
            }
        }
    }

    /** The last range answers with an empty body; the Outlook upload endpoint may use its own property casing. */
    private fun nextExpectedOffset(response: String): Long? = try {
        if (response.isBlank()) null else JSONObject(response).let { value ->
            value.keys().asSequence().firstOrNull { it.equals("nextExpectedRanges", ignoreCase = true) }
                ?.let(value::optJSONArray)?.optString(0)?.substringBefore('-')?.toLongOrNull()
        }
    } catch (exception: JSONException) {
        throw MailProviderException(MailFailure.InvalidResponse, exception)
    }

    /** People relevant to the user: contacts, directory entries and correspondents. */
    suspend fun searchContacts(query: String): List<Contact> {
        val url = baseUrl.newBuilder().addPathSegments("me/people").addQueryParameter("\$search", "\"${query.replace(Regex("[\"\\\\]"), " ")}\"")
            .addQueryParameter("\$select", "displayName,scoredEmailAddresses").addQueryParameter("\$top", "10").build()
        val page = request("GET", url)
        try {
            val people = page.getJSONArray("value")
            return (0 until people.length()).map(people::getJSONObject).flatMap { person ->
                val name = if (person.isNull("displayName")) "" else person.getString("displayName")
                val addresses = person.optJSONArray("scoredEmailAddresses")
                (0 until (addresses?.length() ?: 0)).map { Contact(name, addresses!!.getJSONObject(it).optString("address").trim()) }
            }.filter { isValidRecipient(it.address) }
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
    }

    suspend fun deleteDraft(id: String) { request("DELETE", messageUrl(id)) }

    /** A blank field clears the draft's recipients; an incomplete address leaves them unchanged. */
    private fun draftMessage(draft: Draft): JSONObject {
        val body = JSONObject().put("contentType", if (draft.htmlBody == null) "Text" else "HTML").put("content", draft.htmlBody ?: draft.body)
        val message = JSONObject().put("subject", draft.subject).put("body", body)
        for ((field, value) in listOf("toRecipients" to draft.recipient, "ccRecipients" to draft.cc, "bccRecipients" to draft.bcc)) {
            if (value.isBlank() || areValidRecipients(value)) {
                message.put(field, JSONArray(recipientAddresses(value).map { JSONObject().put("emailAddress", JSONObject().put("address", it)) }))
            }
        }
        return message
    }

    private fun messageUrl(id: String): HttpUrl = baseUrl.newBuilder().addPathSegments("me/messages").addPathSegment(id).build()

    suspend fun loadAttachments(mail: Mail): List<MailAttachment> = loadAttachments(mail.id)

    private suspend fun loadAttachments(messageId: String): List<MailAttachment> {
        val result = mutableListOf<MailAttachment>()
        var url: HttpUrl? = attachmentsUrl(messageId).newBuilder()
            // Graph rejects contentId without the cast, because the base attachment type does not have it.
            .addQueryParameter("\$select", "id,name,contentType,size,isInline,microsoft.graph.fileAttachment/contentId").build()
        val visited = mutableSetOf<String>()
        try {
            while (url != null) {
                if (!visited.add(url.toString())) throw MailProviderException(MailFailure.InvalidResponse)
                val page = request("GET", url)
                val values = page.getJSONArray("value")
                for (i in 0 until values.length()) {
                    val value = values.getJSONObject(i)
                    val type = value.getString("@odata.type")
                    val id = value.getString("id")
                    if (id.isBlank()) throw MailProviderException(MailFailure.InvalidResponse)
                    result.add(MailAttachment(id, value.getString("name"), value.optString("contentType"),
                        type in setOf("#microsoft.graph.fileAttachment", "#microsoft.graph.itemAttachment"), value.getLong("size"),
                        contentId(if (value.isNull("contentId")) null else value.getString("contentId")),
                        cloudLink = type == "#microsoft.graph.referenceAttachment"))
                }
                url = if (page.isNull("@odata.nextLink")) null else page.getString("@odata.nextLink").toHttpUrl()
            }
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        } catch (exception: IllegalArgumentException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
        return result
    }

    /** The web address of a cloud attachment. Only the beta endpoint exposes it, so it is requested when the user opens the link. */
    suspend fun cloudAttachmentUrl(mail: Mail, attachment: MailAttachment): String {
        val value = request("GET", betaUrl.newBuilder().addPathSegments("me/messages").addPathSegment(mail.id)
            .addPathSegment("attachments").addPathSegment(attachment.id).build())
        // The sender controls this value: anything but a web page could start another app.
        return value.optString("sourceUrl").toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()
            ?: throw MailProviderException(MailFailure.InvalidResponse)
    }

    suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File) {
        if (!attachment.downloadable) throw MailProviderException(MailFailure.Rejected)
        val url = messageUrl(mail.id).newBuilder().addPathSegment("attachments")
            .addPathSegment(attachment.id).addPathSegment("\$value").build()
        mailboxPermits.withPermit {
            http.stream(authorized("GET", url, null)) { input ->
                destination.outputStream().use { input.copyTo(it) }
            }
        }
    }

    suspend fun createInboxSubscription(
        notificationUrl: String,
        clientState: String,
        expirationMinutes: Int = 4200,
    ): GraphSubscription {
        val expiration = java.time.Instant.now().plusSeconds(expirationMinutes.coerceIn(60, 4230) * 60L).toString()
        val body = JSONObject()
            .put("changeType", "created,updated")
            .put("notificationUrl", notificationUrl)
            .put("resource", "me/mailFolders('Inbox')/messages")
            .put("expirationDateTime", expiration)
            .put("clientState", clientState)
        val response = request("POST", baseUrl.newBuilder().addPathSegment("subscriptions").build(), body)
        return decodeSubscription(response)
    }

    suspend fun renewSubscription(subscriptionId: String, expirationMinutes: Int = 4200): GraphSubscription {
        val expiration = java.time.Instant.now().plusSeconds(expirationMinutes.coerceIn(60, 4230) * 60L).toString()
        val url = baseUrl.newBuilder().addPathSegment("subscriptions").addPathSegment(subscriptionId).build()
        val response = request("PATCH", url, JSONObject().put("expirationDateTime", expiration))
        return decodeSubscription(response)
    }

    suspend fun deleteSubscription(subscriptionId: String) {
        val url = baseUrl.newBuilder().addPathSegment("subscriptions").addPathSegment(subscriptionId).build()
        request("DELETE", url)
    }

    private fun decodeSubscription(response: JSONObject): GraphSubscription = try {
        val id = response.getString("id")
        if (id.isBlank()) throw MailProviderException(MailFailure.InvalidResponse)
        val expiresAt = OffsetDateTime.parse(response.getString("expirationDateTime")).toInstant().toEpochMilli()
        GraphSubscription(id, expiresAt)
    } catch (exception: JSONException) {
        throw MailProviderException(MailFailure.InvalidResponse, exception)
    } catch (exception: DateTimeParseException) {
        throw MailProviderException(MailFailure.InvalidResponse, exception)
    }

    private suspend fun request(method: String, url: HttpUrl, body: JSONObject? = null, sending: Boolean = false): JSONObject {
        val text = mailboxPermits.withPermit { http.execute(authorized(method, url, body), sending) }.toString(Charsets.UTF_8)
        return try {
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
    }

    private suspend fun authorized(method: String, url: HttpUrl, body: JSONObject?): Request {
        // Never send a bearer token to a pagination link outside this Graph endpoint.
        if (url.scheme != baseUrl.scheme || url.host != baseUrl.host || url.port != baseUrl.port ||
            listOf(baseUrl, betaUrl).none { url.encodedPath.startsWith(it.encodedPath) } || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw MailProviderException(MailFailure.InvalidResponse)
        }
        return Request.Builder().url(url).header("Authorization", "Bearer ${token()}").header("Prefer", if (url.encodedPath.endsWith("/delta")) "IdType=\"ImmutableId\", odata.maxpagesize=100" else "IdType=\"ImmutableId\"")
            .method(method, body?.toString()?.toRequestBody("application/json; charset=utf-8".toMediaType())
                ?: ByteArray(0).toRequestBody().takeIf { method == "POST" }).build()
    }
}

data class GraphSubscription(val id: String, val expirationEpochMs: Long)

internal val Folder.graphName: String
    get() {
        require(this != Folder.Starred) { "Starred is a virtual folder" }
        return id
    }

private const val LINE_BREAK = "\uE000"

/** Text of an HTML body with its line breaks, which jsoup would collapse, so it can be read and quoted. */
internal fun readableText(html: String): String {
    val body = Jsoup.parse(html).body()
    body.select("br,p,div,tr,li,h1,h2,h3,h4,h5,h6").forEach { it.before(TextNode(LINE_BREAK)) }
    return body.text().split(LINE_BREAK).joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
}

internal fun decodeMail(value: JSONObject, folder: Folder, body: String): Mail {
    try {
        val id = value.getString("id")
        if (id.isBlank()) throw MailProviderException(MailFailure.InvalidResponse)
        val sender = value.optJSONObject("from")?.optJSONObject("emailAddress")
        fun addresses(recipients: JSONArray?): String = (0 until (recipients?.length() ?: 0))
            .joinToString(", ") { recipients!!.getJSONObject(it).getJSONObject("emailAddress").getString("address") }
        return Mail(
            id = id,
            sender = sender?.optString("name").orEmpty().ifBlank { sender?.optString("address").orEmpty() },
            address = sender?.optString("address").orEmpty(),
            subject = value.optString("subject").takeUnless { value.isNull("subject") }.orEmpty(), body = body,
            receivedAt = OffsetDateTime.parse(value.getString("receivedDateTime")).toInstant().toEpochMilli(),
            folder = folder, unread = !value.getBoolean("isRead"),
            starred = value.getJSONObject("flag").getString("flagStatus") == "flagged",
            hasAttachments = value.getBoolean("hasAttachments"),
            recipient = addresses(value.getJSONArray("toRecipients")),
            webLink = value.getString("webLink"),
            cc = addresses(value.optJSONArray("ccRecipients")), bcc = addresses(value.optJSONArray("bccRecipients")),
            conversationId = value.optString("conversationId").takeUnless { it.isBlank() || value.isNull("conversationId") },
        )
    } catch (exception: JSONException) {
        throw MailProviderException(MailFailure.InvalidResponse, exception)
    } catch (exception: DateTimeParseException) {
        throw MailProviderException(MailFailure.InvalidResponse, exception)
    }
}
