package it.maicol07.mmail.data

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.UUID
import java.io.File
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

internal class EasClient(private val credentials: EasCredentials, private val deviceId: String, private val endpoint: HttpUrl = easEndpoint(credentials.server)) {
    private val http = MailHttp
    private var folders: List<AccountFolder> = emptyList()
    private val folderIds = mutableMapOf<Folder, String>()
    private val syncKeys = mutableMapOf<Folder, String>()
    private val locations = mutableMapOf<String, Pair<String, String>>()

    /** A large command is encoded into [spool] and streamed from there. */
    private fun commandRequest(name: String, root: EasElement, spool: File? = null): Request {
        val url = endpoint.newBuilder().addQueryParameter("Cmd", name).addQueryParameter("User", credentials.username)
            .addQueryParameter("DeviceId", deviceId).addQueryParameter("DeviceType", "MMail").build()
        val type = "application/vnd.ms-sync.wbxml".toMediaType()
        val body = if (spool == null) EasWbxml.encode(root).toRequestBody(type) else {
            spool.outputStream().buffered().use { EasWbxml.encode(root, it) }
            spool.asRequestBody(type)
        }
        return Request.Builder().url(url).header("Authorization", Credentials.basic(credentials.username, credentials.password, Charsets.UTF_8))
            .header("MS-ASProtocolVersion", "14.1").header("X-MS-PolicyKey", "0").header("User-Agent", "MMail/0.1")
            .post(body).build()
    }

    private suspend fun command(name: String, root: EasElement, sending: Boolean = false, spool: File? = null): EasElement? {
        val request = commandRequest(name, root, spool)
        val bytes = if (spool == null) http.execute(request, sending) else http.upload(request, sending)
        if (bytes.isEmpty() && sending) return null
        val response = EasWbxml.decode(bytes)
        if (response.tag != root.tag) throw MailProviderException(MailFailure.InvalidResponse)
        return response
    }
    private fun success(value: EasElement, tag: String) {
        when (value.value(tag)) {
            "1" -> Unit
            "141", "142", "143", "144" -> throw MailProviderException(MailFailure.DevicePolicy)
            else -> throw MailProviderException(MailFailure.Rejected)
        }
    }
    suspend fun loadFolders(): List<AccountFolder> {
        val root = command("FolderSync", eas("7:FolderSync", eas("7:SyncKey", "0"))) ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(root, "7:Status")
        val values = root.child("7:Changes")?.children?.filter { it.tag == "7:Add" } ?: throw MailProviderException(MailFailure.InvalidResponse)
        val aliases = values.associate { value ->
            val id = value.value("7:ServerId")
            if (id.isBlank()) throw MailProviderException(MailFailure.InvalidResponse)
            id to when (value.value("7:Type")) { "2" -> Folder.Inbox; "3" -> Folder.Drafts; "4" -> Folder.Trash; "5" -> Folder.Sent; else -> Folder(id) }
        }
        if (aliases.size != values.size) throw MailProviderException(MailFailure.InvalidResponse)
        val decoded = values.filter { it.value("7:Type") in setOf("1", "2", "3", "4", "5", "6", "12") }.map { value ->
            val folder = aliases.getValue(value.value("7:ServerId"))
            val parentId = value.value("7:ParentId")
            AccountFolder(folder, value.value("7:DisplayName"), if (parentId == "0") null else aliases[parentId], unreadCount = null)
        }
        // Folder paths must never contain a server-provided parent cycle.
        for (folder in decoded) {
            val visited = mutableSetOf<Folder>()
            var parent: AccountFolder? = folder
            while (parent != null) {
                if (!visited.add(parent.folder)) throw MailProviderException(MailFailure.InvalidResponse)
                parent = decoded.find { it.folder == parent?.parent }
            }
        }
        folderIds.clear()
        aliases.forEach { (id, folder) -> folderIds[folder] = id }
        folders = decoded
        return folders
    }
    suspend fun loadMailbox(): MailboxState {
        loadFolders()
        syncKeys.clear()
        var state = MailboxState(folders = folders, unavailableFolders = Folder.entries.toSet() - folderIds.keys - Folder.Starred)
        for (folder in listOf(Folder.Inbox, Folder.Sent, Folder.Trash, Folder.Junk).filter { it in folderIds }) state = loadFolder(state, folder)
        return state
    }
    private fun collection(id: String, key: String, vararg children: EasElement): EasElement =
        eas("0:Sync", eas("0:Collections", eas("0:Collection", eas("0:SyncKey", key), eas("0:CollectionId", id), *children)))
    private suspend fun sync(folder: Folder, key: String, vararg children: EasElement): EasElement {
        val id = folderIds[folder] ?: throw MailProviderException(MailFailure.Rejected)
        val root = command("Sync", collection(id, key, *children)) ?: throw MailProviderException(MailFailure.InvalidResponse)
        root.child("0:Status")?.let { success(root, "0:Status") }
        val result = root.child("0:Collections")?.child("0:Collection") ?: throw MailProviderException(MailFailure.InvalidResponse)
        if (result.value("0:Status") == "3") throw MailProviderException(MailFailure.Rejected, InvalidSyncKeyException())
        success(result, "0:Status")
        if (result.value("0:CollectionId") != id) throw MailProviderException(MailFailure.InvalidResponse)
        return result
    }
    suspend fun loadFolder(state: MailboxState, folder: Folder): MailboxState {
        if (folder == Folder.Starred || folder in state.loadedFolders) return state
        val initial = sync(folder, "0")
        syncKeys[folder] = initial.value("0:SyncKey")
        return page(state, folder, initial.value("0:SyncKey"))
    }
    suspend fun loadMore(state: MailboxState, folder: Folder): MailboxState {
        val source = if (folder == Folder.Starred) state.nextPages.keys.firstOrNull { it != Folder.Trash } ?: return state else folder
        return page(state, source, state.nextPages[source] ?: return state)
    }
    private suspend fun page(state: MailboxState, folder: Folder, cursor: String): MailboxState {
        // A mutation may advance this collection's key after the list cursor was published.
        val key = syncKeys[folder] ?: cursor
        val result = sync(folder, key, eas("0:GetChanges", "1"), eas("0:WindowSize", "100"),
            eas("0:Options", eas("17:BodyPreference", eas("17:Type", "2"), eas("17:TruncationSize", "512"))))
        val next = result.value("0:SyncKey")
        val commands = result.child("0:Commands")?.children.orEmpty()
        var messages = state.messages
        for (item in commands) {
            val id = messageId(folderIds.getValue(folder), item.value("0:ServerId"))
            when (item.tag) {
                "0:Add" -> messages = messages.filterNot { it.id == id } + decode(id, folder, item.child("0:ApplicationData") ?: throw MailProviderException(MailFailure.InvalidResponse))
                "0:Delete", "0:SoftDelete" -> messages = messages.filterNot { it.id == id }
                "0:Change" -> {
                    // Fetch complete properties rather than treating a partial delta as a full message.
                    val old = messages.find { it.id == id }
                    if (old != null) messages = messages.filterNot { it.id == id } + loadMessage(old).copy(attachments = old.attachments, opened = old.opened)
                }
                else -> throw MailProviderException(MailFailure.InvalidResponse)
            }
        }
        val more = result.child("0:MoreAvailable") != null
        if (more && next == key) throw MailProviderException(MailFailure.InvalidResponse)
        syncKeys[folder] = next
        return state.copy(messages = messages, loadedFolders = state.loadedFolders + folder,
            nextPages = (state.nextPages - folder).let { if (more) it + (folder to next) else it }, syncCursors = state.syncCursors + (folder to next))
    }

    /** Continues each loaded folder from its last SyncKey; an invalid or missing key resynchronizes that folder from scratch. */
    suspend fun sync(state: MailboxState): MailboxState {
        if (state.loadedFolders.isEmpty()) return loadMailbox()
        loadFolders()
        var result = state.copy(folders = folders, unavailableFolders = Folder.entries.toSet() - folderIds.keys - Folder.Starred)
        for (folder in state.loadedFolders - Folder.Starred) {
            val key = syncKeys[folder] ?: state.syncCursors[folder]
            result = try {
                if (folder !in folderIds || key == null) throw MailProviderException(MailFailure.Rejected, InvalidSyncKeyException())
                page(result, folder, key)
            } catch (exception: MailProviderException) {
                if (exception.cause !is InvalidSyncKeyException) throw exception
                syncKeys.remove(folder)
                val reset = result.withChanges(emptyList()) { it.folder == folder }.copy(loadedFolders = result.loadedFolders - folder,
                    nextPages = result.nextPages - folder, syncCursors = result.syncCursors - folder)
                // A folder removed on the server simply disappears.
                if (folder in folderIds) loadFolder(reset, folder) else reset
            }
        }
        return result
    }
    suspend fun loadMessage(mail: Mail): Mail = decode(mail.id, mail.folder, messageProperties(mail))
        .let { it.copy(readOnly = mail.readOnly, conversationId = it.conversationId ?: mail.conversationId) }

    private suspend fun messageProperties(mail: Mail): EasElement {
        val longId = mail.id.takeIf { mail.readOnly }?.removePrefix(SEARCH_ID_PREFIX)
        val target = if (longId != null) listOf(eas("15:LongId", longId))
            else locate(mail.id).let { (folderId, serverId) -> listOf(eas("0:CollectionId", folderId), eas("0:ServerId", serverId)) }
        val root = command("ItemOperations", eas("20:ItemOperations", eas("20:Fetch", eas("20:Store", "Mailbox"),
            *target.toTypedArray(), eas("20:Options", eas("17:BodyPreference", eas("17:Type", "2"))))))
            ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(root, "20:Status")
        val result = root.child("20:Response")?.child("20:Fetch") ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(result, "20:Status")
        if (target.any { result.value(it.tag) != it.text }) throw MailProviderException(MailFailure.InvalidResponse)
        return result.child("20:Properties") ?: throw MailProviderException(MailFailure.InvalidResponse)
    }

    /** Search hits carry a LongId but no ServerId, so they can be fetched but not changed or moved. */
    suspend fun search(state: MailboxState, folder: Folder, terms: String, cursor: String?): MailboxState {
        val collection = folderIds[folder] ?: throw MailProviderException(MailFailure.Rejected)
        val start = if (cursor == null) 0 else cursor.toIntOrNull() ?: throw MailProviderException(MailFailure.InvalidResponse)
        val options = listOfNotNull(eas("15:RebuildResults").takeIf { cursor == null }, eas("15:Range", "$start-${start + SEARCH_PAGE - 1}"),
            eas("17:BodyPreference", eas("17:Type", "2"), eas("17:TruncationSize", "512")))
        val root = command("Search", eas("15:Search", eas("15:Store", eas("15:Name", "Mailbox"),
            eas("15:Query", eas("15:And", eas("0:Class", "Email"), eas("0:CollectionId", collection), eas("15:FreeText", terms))),
            eas("15:Options", *options.toTypedArray())))) ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(root, "15:Status")
        val store = root.child("15:Response")?.child("15:Store") ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(store, "15:Status")
        val loaded = state.messages.filter { it.folder == folder && !it.readOnly }
        // An empty result set is a single Result without children.
        val hits = store.children.filter { it.tag == "15:Result" && it.children.isNotEmpty() }.map { result ->
            val longId = result.value("15:LongId")
            if (longId.isBlank() || result.value("0:CollectionId") != collection) throw MailProviderException(MailFailure.InvalidResponse)
            decode(SEARCH_ID_PREFIX + longId, folder, result.child("15:Properties") ?: throw MailProviderException(MailFailure.InvalidResponse))
                .copy(readOnly = true)
        // ponytail: hits have no ServerId, so synced duplicates are matched by date, sender and subject.
        }.filterNot { hit -> loaded.any { it.receivedAt == hit.receivedAt && it.address == hit.address && it.subject == hit.subject } }
        val total = store.child("15:Total")?.text?.let { it.toIntOrNull() ?: throw MailProviderException(MailFailure.InvalidResponse) } ?: 0
        return state.withSearchResults(folder, terms, hits, (start + SEARCH_PAGE).takeIf { it < total }?.toString())
    }

    /** Searches the organization's global address list. */
    suspend fun searchContacts(query: String): List<Contact> {
        val root = command("Search", eas("15:Search", eas("15:Store", eas("15:Name", "GAL"), eas("15:Query", query),
            eas("15:Options", eas("15:Range", "0-9"))))) ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(root, "15:Status")
        val store = root.child("15:Response")?.child("15:Store") ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(store, "15:Status")
        return store.children.filter { it.tag == "15:Result" }.mapNotNull { it.child("15:Properties") }
            .map { Contact(it.child("16:DisplayName")?.text.orEmpty(), it.child("16:EmailAddress")?.text.orEmpty().trim()) }
            .filter { isValidRecipient(it.address) }
    }

    suspend fun loadAttachments(mail: Mail): List<MailAttachment> =
        messageProperties(mail).child("17:Attachments")?.children.orEmpty().map { value ->
            val id = value.value("17:FileReference")
            if (id.isBlank()) throw MailProviderException(MailFailure.InvalidResponse)
            val size = value.child("17:EstimatedDataSize")?.text?.let {
                it.toLongOrNull()?.takeIf { size -> size >= 0 } ?: throw MailProviderException(MailFailure.InvalidResponse)
            }
            MailAttachment(id, value.value("17:DisplayName"), value.child("17:ContentType")?.text.orEmpty(), size = size,
                contentId = contentId(value.child("17:ContentId")?.text))
        }

    suspend fun downloadAttachment(attachment: MailAttachment, destination: File) {
        val request = commandRequest("ItemOperations", eas("20:ItemOperations", eas("20:Fetch", eas("20:Store", "Mailbox"), eas("17:FileReference", attachment.id))))
        val root = http.stream(request) { input -> destination.outputStream().use { EasWbxml.decodeAttachment(input, it) } }
        if (root.tag != "20:ItemOperations") throw MailProviderException(MailFailure.InvalidResponse)
        success(root, "20:Status")
        val result = root.child("20:Response")?.child("20:Fetch") ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(result, "20:Status")
        if (result.value("17:FileReference") != attachment.id) throw MailProviderException(MailFailure.InvalidResponse)
        val data = result.child("20:Properties")?.child("20:Data") ?: throw MailProviderException(MailFailure.InvalidResponse)
        if (data.opaque == null) throw MailProviderException(MailFailure.InvalidResponse)
    }
    private suspend fun change(id: String, property: EasElement) {
        val (folderId, serverId) = locate(id)
        val folder = folderIds.entries.find { it.value == folderId }?.key ?: throw MailProviderException(MailFailure.Rejected)
        val key = syncKeys[folder] ?: throw MailProviderException(MailFailure.Rejected)
        val result = sync(folder, key, eas("0:GetChanges", "0"), eas("0:Commands", eas("0:Change", eas("0:ServerId", serverId), eas("0:ApplicationData", property))))
        val changed = result.child("0:Responses")?.child("0:Change") ?: throw MailProviderException(MailFailure.InvalidResponse)
        success(changed, "0:Status")
        if (changed.value("0:ServerId") != serverId) throw MailProviderException(MailFailure.InvalidResponse)
        syncKeys[folder] = result.value("0:SyncKey")
    }
    suspend fun setRead(id: String, read: Boolean) = change(id, eas("2:Read", if (read) "1" else "0"))
    suspend fun setStarred(id: String, starred: Boolean) = change(id, if (starred) eas("2:Flag", eas("2:Status", "2"), eas("2:FlagType", "Follow up")) else eas("2:Flag"))
    suspend fun move(id: String, destination: Folder) {
        val (folderId, serverId) = locate(id)
        val target = folderIds[destination] ?: throw MailProviderException(MailFailure.Rejected)
        val root = command("MoveItems", eas("5:MoveItems", eas("5:Move", eas("5:SrcMsgId", serverId), eas("5:SrcFldId", folderId), eas("5:DstFldId", target))))
            ?: throw MailProviderException(MailFailure.InvalidResponse)
        val result = root.child("5:Response") ?: throw MailProviderException(MailFailure.InvalidResponse)
        if (result.value("5:Status") != "3") throw MailProviderException(MailFailure.Rejected)
        locations[id] = target to result.value("5:DstMsgId")
    }
    suspend fun send(draft: Draft) =
        sendMime(draft.source, EasElement("21:Mime", opaque = outgoingMime(credentials.address, draft, null)), null)

    suspend fun send(draft: Draft, staged: StagedAttachments) {
        val mime = File(staged.directory, "message.eml")
        outgoingMime(credentials.address, draft, null, staged.files, mime)
        if (mime.length() > Int.MAX_VALUE) throw MailProviderException(MailFailure.AttachmentTooLarge)
        sendMime(draft.source, EasElement("21:Mime", opaqueFile = mime), File(staged.directory, "request.wbxml"))
    }

    /** Recipients come from [mime] only; the server appends the original and, when forwarding, its attachments. */
    private suspend fun sendMime(origin: DraftSource?, mime: EasElement, spool: File?) {
        val source = origin?.let { locate(it.id) }
        val name = when (origin?.kind) {
            null -> "SendMail"
            DraftKind.Reply, DraftKind.ReplyAll -> "SmartReply"
            DraftKind.Forward -> "SmartForward"
        }
        val children = mutableListOf(eas("21:ClientId", UUID.randomUUID().toString()), eas("21:SaveInSentItems"))
        if (source != null) children.add(eas("21:Source", eas("21:FolderId", source.first), eas("21:ItemId", source.second)))
        children.add(mime)
        try {
            val result = command(name, eas("21:$name", *children.toTypedArray()), sending = true, spool = spool)
            if (result != null) success(result, "21:Status")
        } catch (exception: MailProviderException) {
            if (exception.failure == MailFailure.InvalidResponse) throw MailProviderException(MailFailure.SendUncertain, exception)
            throw exception
        }
    }
    suspend fun pingInbox(heartbeatSeconds: Int = 480): EasPingResult {
        if (Folder.Inbox !in folderIds) loadFolders()
        val inboxId = folderIds[Folder.Inbox] ?: throw MailProviderException(MailFailure.Rejected)
        val clamped = heartbeatSeconds.coerceIn(60, 3540)
        val root = eas(
            "13:Ping",
            eas("13:HeartbeatInterval", clamped.toString()),
            eas("13:Folders", eas("13:Folder", eas("13:Id", inboxId), eas("13:Class", "Email"))),
        )
        val pingClient = mailHttpClient.newBuilder()
            .readTimeout(clamped + 60L, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(clamped + 90L, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val bytes = http.read(commandRequest("Ping", root), sending = false, transport = pingClient) {
            it.byteStream().readLimited(16 * 1024 * 1024)
        }
        val response = EasWbxml.decode(bytes)
        if (response.tag != "13:Ping") throw MailProviderException(MailFailure.InvalidResponse)
        val status = response.value("13:Status").toIntOrNull() ?: throw MailProviderException(MailFailure.InvalidResponse)
        val changed = response.child("13:Folders")?.children
            ?.filter { it.tag == "13:Folder" }
            ?.map { it.text }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val suggested = response.child("13:HeartbeatInterval")?.text?.toIntOrNull()
        return EasPingResult(status = status, changedFolderIds = changed, suggestedHeartbeatSeconds = suggested)
    }

    /** Synced IDs encode their original location, so cached messages remain usable after a restart. */
    private fun locate(id: String): Pair<String, String> = locations[id] ?: try {
        val folderId = String(Base64.getUrlDecoder().decode(id.substringBefore(':', "")))
        val serverId = id.substringAfter(':', "")
        if (folderId.isEmpty() || serverId.isEmpty()) throw MailProviderException(MailFailure.Rejected)
        folderId to serverId
    } catch (exception: IllegalArgumentException) { throw MailProviderException(MailFailure.Rejected, exception) }
    private fun messageId(folder: String, serverId: String): String {
        if (serverId.isBlank()) throw MailProviderException(MailFailure.InvalidResponse)
        val id = Base64.getUrlEncoder().withoutPadding().encodeToString(folder.toByteArray()) + ":" + serverId
        locations[id] = folder to serverId
        return id
    }
    internal fun decode(id: String, folder: Folder, value: EasElement): Mail {
        val from = value.value("2:From")
        val (sender, address) = senderAddress(from)
        val body = value.child("17:Body")
        val content = body?.child("17:Data")?.text.orEmpty()
        val type = body?.child("17:Type")?.text
        val html = content.takeIf { type == "2" }
        val date = value.value("2:DateReceived")
        val received = try { OffsetDateTime.parse(date) } catch (exception: DateTimeParseException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
        return Mail(id, sender, address, value.child("2:Subject")?.text.orEmpty(), html?.let { Jsoup.parse(it).wholeText() } ?: content,
            folder, value.value("2:Read") == "0", value.child("2:Flag")?.child("2:Status")?.text == "2",
            value.child("17:Attachments")?.children?.isNotEmpty() == true, value.child("2:To")?.text.orEmpty(), htmlBody = html,
            receivedAt = received.toInstant().toEpochMilli(), cc = value.child("2:Cc")?.text.orEmpty(),
            conversationId = value.child("22:ConversationId")?.opaque?.takeIf { it.isNotEmpty() }?.toHexString())
    }
}

data class EasPingResult(
    val status: Int,
    val changedFolderIds: List<String> = emptyList(),
    val suggestedHeartbeatSeconds: Int? = null,
) {
    /** EAS Ping Status 2 means changes were detected in one or more monitored folders. */
    val hasChanges: Boolean get() = status == 2

    /** Status 1 means that the heartbeat expired without changes; any status above 2 is an error. */
    val succeeded: Boolean get() = status == 1 || status == 2

    /** The interval the server asks for, or null when repeating the request with it would change nothing. */
    fun adjustedHeartbeat(current: Int): Int? = suggestedHeartbeatSeconds?.coerceIn(60, 3540)?.takeIf { it != current }
}

/** Sync Status 3: the server no longer accepts the SyncKey. */
private class InvalidSyncKeyException : Exception("Invalid SyncKey")

private const val SEARCH_PAGE = 50
/** '~' is outside the Base64url alphabet used by synced message IDs. */
private const val SEARCH_ID_PREFIX = "~"

internal fun easEndpoint(server: String): HttpUrl {
    val url = try { server.toHttpUrl() } catch (exception: IllegalArgumentException) { throw MailProviderException(MailFailure.Rejected, exception) }
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) throw MailProviderException(MailFailure.Rejected)
    return if (url.encodedPath == "/") url.newBuilder().addPathSegment("Microsoft-Server-ActiveSync").build() else url
}
