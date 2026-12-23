package it.maicol07.mmail.data

import com.sun.mail.imap.AppendUID
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import com.sun.mail.smtp.SMTPSendFailedException
import com.sun.mail.smtp.SMTPTransport
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.UnsupportedEncodingException
import java.nio.charset.Charset
import java.util.Base64
import java.util.Properties
import javax.mail.Address
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.FolderClosedException
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.StoreClosedException
import javax.mail.UIDFolder
import javax.mail.event.MessageChangedListener
import javax.mail.event.MessageCountEvent
import javax.mail.event.MessageCountListener
import javax.mail.internet.ContentType
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility
import javax.mail.internet.ParseException
import javax.mail.search.BodyTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.HeaderTerm
import javax.mail.search.OrTerm
import javax.mail.search.RecipientStringTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm
import javax.mail.util.SharedFileInputStream
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import javax.mail.Folder as ServerFolder

/** Where a message is on the server; UIDs are only meaningful together with their folder's UIDVALIDITY. */
private data class ImapLocation(val folder: String, val validity: Long, val uid: Long)

/**
 * How far a folder is synchronized: messages from UID [floor] on are tracked, with flags as of [modSeq], which is not
 * positive when the server lacks CONDSTORE.
 */
private data class ImapCursor(val validity: Long, val modSeq: Long, val floor: Long) {
    override fun toString() = "$validity:$modSeq:$floor"

    companion object {
        fun parse(value: String): ImapCursor {
            val parts = value.split(':').map { it.toLongOrNull() ?: throw MailProviderException(MailFailure.InvalidResponse) }
            if (parts.size != 3) throw MailProviderException(MailFailure.InvalidResponse)
            return ImapCursor(parts[0], parts[1], parts[2])
        }
    }
}

/**
 * IMAP mailbox and SMTP submission of one account. One IMAP connection serves every operation and closes shortly after
 * the last one, because servers limit connections per user and mobile networks drop idle ones silently.
 */
internal class ImapClient(
    private val credentials: ImapCredentials,
    /** Null uses the platform's trusted certificates; only tests replace it. */
    private val sockets: SSLSocketFactory? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var connection: IMAPStore? = null
    private var closing: Job? = null
    private var folders: List<AccountFolder> = emptyList()
    private var serverNames: Map<Folder, String> = emptyMap()
    /** Messages moved in this session keep the ID the UI knows; both maps are only touched while holding [mutex]. */
    private val locations = mutableMapOf<String, ImapLocation>()
    private val ids = mutableMapOf<ImapLocation, String>()

    // Connections

    private fun session(protocol: String, server: MailServer, readTimeoutMs: Int): Session = Session.getInstance(Properties().apply {
        fun set(name: String, value: Any) { put("mail.$protocol.$name", value) }
        when (server.security) {
            MailSecurity.Tls -> set("ssl.enable", "true")
            MailSecurity.StartTls -> { set("starttls.enable", "true"); set("starttls.required", "true") }
        }
        set("ssl.checkserveridentity", "true")
        set("socketFactory.fallback", "false")
        sockets?.let { set("ssl.socketFactory", it) }
        set("connectiontimeout", "$CONNECT_TIMEOUT_MS")
        set("timeout", "$readTimeoutMs")
        set("writetimeout", "$SEND_TIMEOUT_MS")
        // IMAP only: reading a body must not mark it as read, and the default 16 KiB chunks make attachments slow.
        set("peek", "true")
        set("fetchsize", "${1024 * 1024}")
        set("auth", "true")
    })

    private fun openStore(readTimeoutMs: Int): IMAPStore {
        val store = session("imap", credentials.imap, readTimeoutMs).getStore("imap") as IMAPStore
        mapped(connecting = true) { store.connect(credentials.imap.host, credentials.imap.port, credentials.username, credentials.password) }
        return store
    }

    private suspend fun <T> connected(block: (IMAPStore) -> T): T = mutex.withLock {
        closing?.cancel()
        withContext(Dispatchers.IO) {
            try {
                val store = connection?.takeIf { it.isConnected } ?: openStore(READ_TIMEOUT_MS).also { connection = it }
                mapped(connecting = false) { block(store) }
            } finally {
                closing = scope.launch {
                    delay(LINGER_MS)
                    mutex.withLock { closeConnection() }
                }
            }
        }
    }

    private fun closeConnection() {
        try { connection?.close() } catch (_: MessagingException) { /* The connection was already lost. */ }
        connection = null
    }

    /** Closes the connection now, when the account is removed. */
    suspend fun close() = mutex.withLock {
        closing?.cancel()
        withContext(Dispatchers.IO) { closeConnection() }
    }

    /** Never expunges on close: that would delete messages another client marked. */
    private fun <T> opened(store: IMAPStore, name: String, mode: Int, block: (IMAPFolder) -> T): T {
        val folder = store.getFolder(name) as IMAPFolder
        folder.open(mode)
        try { return block(folder) } finally { if (folder.isOpen) folder.close(false) }
    }

    // Folders

    suspend fun loadFolders(): List<AccountFolder> = connected { listFolders(it) }

    private fun listFolders(store: IMAPStore): List<AccountFolder> {
        val listed = store.defaultFolder.list("*").map { it as IMAPFolder }
            .filter { it.type and ServerFolder.HOLDS_MESSAGES != 0 && it.attributes.none { flag -> flag.equals("\\NonExistent", true) } }
        val names = mutableMapOf<Folder, String>()
        listed.find { it.fullName.equals("INBOX", true) }?.let { names[Folder.Inbox] = it.fullName }
        // Folders the server marks win over those only recognized by name.
        for (folder in listed) specialUse.entries.find { (flag, _) -> folder.attributes.any { it.equals(flag, true) } }
            ?.let { (_, alias) -> if (folder.fullName !in names.values) names.putIfAbsent(alias, folder.fullName) }
        for (folder in listed) {
            val parent = folder.fullName.substringBeforeLast(folder.separator, "")
            if (folder.fullName in names.values || (parent.isNotEmpty() && !parent.equals("INBOX", true))) continue
            commonNames.entries.find { folder.name.lowercase() in it.value }?.let { names.putIfAbsent(it.key, folder.fullName) }
        }
        val aliases = names.entries.associate { it.value to it.key }
        // The prefix keeps a server folder called "drafts" apart from the canonical aliases.
        val known = listed.associate { it.fullName to (aliases[it.fullName] ?: Folder("imap:${it.fullName}")) }
        folders = listed.map { folder ->
            val parent = generateSequence(folder.fullName.substringBeforeLast(folder.separator, "")) { it.substringBeforeLast(folder.separator, "") }
                .takeWhile { it.isNotEmpty() }.firstNotNullOfOrNull { known[it] }
            AccountFolder(known.getValue(folder.fullName), folder.name, parent, unreadCount = null)
        }
        serverNames = known.entries.associate { it.value to it.key }
        return folders
    }

    private fun serverName(store: IMAPStore, folder: Folder): String {
        if (serverNames.isEmpty()) listFolders(store)
        return serverNames[folder] ?: throw MailProviderException(MailFailure.Rejected)
    }

    /** New accounts on some servers only have an Inbox. */
    private fun serverNameOrCreate(store: IMAPStore, folder: Folder, name: String): String {
        if (serverNames.isEmpty()) listFolders(store)
        serverNames[folder]?.let { return it }
        val created = (store.personalNamespaces.firstOrNull() ?: store.defaultFolder).getFolder(name)
        if (!created.create(ServerFolder.HOLDS_MESSAGES)) throw MailProviderException(MailFailure.Rejected)
        listFolders(store)
        return serverNames[folder] ?: throw MailProviderException(MailFailure.Rejected)
    }

    // Lists and sync

    suspend fun loadMailbox(): MailboxState = connected { loadMailbox(it) }

    private fun loadMailbox(store: IMAPStore): MailboxState {
        listFolders(store)
        return reload(store, withFolders(MailboxState()), Folder.Inbox)
    }

    private fun withFolders(state: MailboxState) =
        state.copy(folders = folders, unavailableFolders = Folder.entries.toSet() - serverNames.keys - Folder.Starred)

    suspend fun loadFolder(state: MailboxState, folder: Folder): MailboxState =
        if (folder == Folder.Starred || folder in state.loadedFolders) state else connected { reload(it, state, folder) }

    suspend fun loadMore(state: MailboxState, folder: Folder): MailboxState {
        val source = if (folder == Folder.Starred) state.nextPages.keys.firstOrNull { it != Folder.Trash } ?: return state else folder
        if (source !in state.nextPages) return state
        return connected { store ->
            opened(store, serverName(store, source), ServerFolder.READ_ONLY) { remote ->
                val cursor = state.syncCursors[source]?.let(ImapCursor::parse)
                if (cursor == null || cursor.validity != remote.uidValidity) reload(remote, state, source)
                else page(remote, state, source, remote.messageCount - messagesFrom(remote, cursor.floor).size, cursor.modSeq) { false }
            }
        }
    }

    private fun reload(store: IMAPStore, state: MailboxState, folder: Folder): MailboxState =
        opened(store, serverName(store, folder), ServerFolder.READ_ONLY) { reload(it, state, folder) }

    private fun reload(remote: IMAPFolder, state: MailboxState, folder: Folder): MailboxState =
        page(remote, state, folder, remote.messageCount, remote.highestModSeq) { it.folder == folder }

    /** Adds the page ending at message number [end], replacing the messages matching [replaced] that are not in it. */
    private fun page(
        remote: IMAPFolder, state: MailboxState, folder: Folder, end: Int, modSeq: Long, replaced: (Mail) -> Boolean,
    ): MailboxState {
        val start = maxOf(1, end - PAGE + 1)
        val messages = if (end < 1) emptyList() else remote.getMessages(start, end).toList()
        val mails = summaries(remote, folder, messages)
        val pageIds = mails.mapTo(HashSet()) { it.id }
        val floor = if (start > 1) remote.getUID(messages.first()) else 1L
        return state.withChanges(mails) { replaced(it) && it.id !in pageIds }.copy(
            loadedFolders = state.loadedFolders + folder,
            nextPages = if (start > 1) state.nextPages + (folder to "$floor") else state.nextPages - folder,
            syncCursors = state.syncCursors + (folder to ImapCursor(remote.uidValidity, modSeq, floor).toString()),
        )
    }

    /** Messages with at least UID [floor]; `*` always matches the last message, even one below it. */
    private fun messagesFrom(remote: IMAPFolder, floor: Long): Map<Long, Message> =
        if (remote.messageCount == 0) emptyMap()
        else remote.getMessagesByUID(floor, UIDFolder.LASTUID).filterNotNull().associateBy { remote.getUID(it) }.filterKeys { it >= floor }

    suspend fun sync(state: MailboxState): MailboxState = connected { store ->
        if (state.loadedFolders.isEmpty()) return@connected loadMailbox(store)
        listFolders(store)
        (state.loadedFolders - Folder.Starred).fold(withFolders(state)) { result, folder ->
            // A folder removed on the server simply disappears.
            if (folder in serverNames) opened(store, serverName(store, folder), ServerFolder.READ_ONLY) { sync(it, result, folder) }
            else result.withoutFolder(folder)
        }
    }

    /** Compares UIDs to find new and deleted messages; CONDSTORE only narrows down which flags to read again. */
    private fun sync(remote: IMAPFolder, state: MailboxState, folder: Folder): MailboxState {
        val cursor = state.syncCursors[folder]?.let(ImapCursor::parse)
        if (cursor == null || cursor.validity != remote.uidValidity) return reload(remote, state, folder)
        val modSeq = remote.highestModSeq
        val present = messagesFrom(remote, cursor.floor)
        /** Null for a message moved here by an earlier session, whose cached ID still points to its old folder. */
        fun uid(mail: Mail): Long? = locate(mail.id).takeIf { it.folder == remote.fullName && it.validity == cursor.validity }?.uid
        val known = state.messages.filter { it.folder == folder }.mapNotNullTo(HashSet()) { uid(it) }
        val added = present.filterKeys { it !in known }
        val changed = when {
            present.isEmpty() -> emptyMap()
            modSeq <= 0 || cursor.modSeq <= 0 -> present
            modSeq == cursor.modSeq -> emptyMap()
            else -> remote.getMessagesByUIDChangedSince(cursor.floor, UIDFolder.LASTUID, cursor.modSeq).filterNotNull().associateBy { remote.getUID(it) }
        }
        val reread = added + changed
        if (reread.isNotEmpty()) remote.fetch(reread.values.toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.FLAGS) })
        val arrived = added.values.filterNot { it.isSet(Flags.Flag.DELETED) }
        if (arrived.size > MAX_CHANGES) return reload(remote, state, folder)
        val messages = state.messages.mapNotNull { mail ->
            if (mail.folder != folder) return@mapNotNull mail
            val uid = uid(mail) ?: return@mapNotNull null
            val update = changed[uid]
            when {
                // Search hits older than the loaded pages are not tracked.
                uid < cursor.floor -> mail
                uid !in present || update?.isSet(Flags.Flag.DELETED) == true -> null
                update != null -> mail.copy(unread = !update.isSet(Flags.Flag.SEEN), starred = update.isSet(Flags.Flag.FLAGGED))
                else -> mail
            }
        }
        return state.copy(messages = messages, syncCursors = state.syncCursors + (folder to cursor.copy(modSeq = modSeq).toString()))
            .withChanges(summaries(remote, folder, arrived)) { false }
    }

    suspend fun search(state: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState = connected { store ->
        val below = if (cursor == null) Long.MAX_VALUE else cursor.toLongOrNull() ?: throw MailProviderException(MailFailure.InvalidResponse)
        opened(store, serverName(store, folder), ServerFolder.READ_ONLY) { remote ->
            val term = OrTerm(arrayOf<SearchTerm>(SubjectTerm(query), FromStringTerm(query), RecipientStringTerm(Message.RecipientType.TO, query), BodyTerm(query)))
            val hits = matches(remote, term).filterKeys { it < below }.entries.sortedByDescending { it.key }
            val page = hits.take(SEARCH_PAGE)
            state.withSearchResults(folder, query, summaries(remote, folder, page.map { it.value }), page.lastOrNull()?.key?.takeIf { hits.size > page.size }?.toString())
        }
    }

    /** [IMAPFolder.search] would download the whole folder to search it here when the server refuses a query. */
    private fun matches(remote: IMAPFolder, term: SearchTerm): Map<Long, Message> {
        if (remote.messageCount == 0) return emptyMap()
        val numbers = remote.doCommand { protocol -> protocol.search(term) } as IntArray? ?: return emptyMap()
        val messages = numbers.map { remote.getMessage(it) }
        remote.fetch(messages.toTypedArray(), FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
        return messages.associateBy { remote.getUID(it) }
    }

    private fun summaries(remote: IMAPFolder, folder: Folder, messages: List<Message>): List<Mail> {
        if (messages.isEmpty()) return emptyList()
        remote.fetch(messages.toTypedArray(), FetchProfile().apply {
            add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.CONTENT_INFO); add(UIDFolder.FetchProfileItem.UID)
            threadHeaders.forEach(::add)
        })
        return messages.filterNot { it.isSet(Flags.Flag.DELETED) }.map { summary(remote, folder, it) }
    }

    // ponytail: summaries have no text preview; fetch the start of each text part if lists need one.
    private fun summary(remote: IMAPFolder, folder: Folder, message: Message): Mail {
        val from = message.from?.firstOrNull() as? InternetAddress
        val hasAttachments = try { leaves(message).any { (_, part) -> isAttachment(part) } } catch (exception: MessagingException) {
            // One malformed structure must not fail the page; a lost connection must.
            if (failure(exception, connecting = false) == MailFailure.Network) throw exception
            false
        }
        return Mail(
            id = id(ImapLocation(remote.fullName, remote.uidValidity, remote.getUID(message))),
            sender = from?.let { it.personal?.ifBlank { null } ?: it.address }.orEmpty(), address = from?.address.orEmpty(),
            subject = message.subject.orEmpty(), body = "", folder = folder,
            unread = !message.isSet(Flags.Flag.SEEN), starred = message.isSet(Flags.Flag.FLAGGED), hasAttachments = hasAttachments,
            recipient = addresses(message.getRecipients(Message.RecipientType.TO)),
            receivedAt = (message.receivedDate ?: message.sentDate)?.time,
            cc = addresses(message.getRecipients(Message.RecipientType.CC)), bcc = addresses(message.getRecipients(Message.RecipientType.BCC)),
            conversationId = threadHeaders.firstNotNullOfOrNull { messageIds(message, it).firstOrNull() },
        )
    }

    /** In order of preference for finding the message that started the thread. */
    private val threadHeaders = listOf("References", "In-Reply-To", "Message-ID")

    private fun messageIds(message: Message, header: String): List<String> =
        Regex("<[^<>\\s]+>").findAll(message.getHeader(header)?.joinToString(" ").orEmpty()).map { it.value }.toList()

    private fun addresses(values: Array<Address>?): String = values.orEmpty().joinToString(", ") { (it as? InternetAddress)?.toUnicodeString() ?: it.toString() }

    // Messages

    private fun <T> withMessage(store: IMAPStore, id: String, mode: Int, block: (IMAPFolder, Message) -> T): T {
        val location = locate(id)
        return opened(store, location.folder, mode) { remote ->
            block(remote, message(remote, location) ?: throw MailProviderException(MailFailure.Rejected))
        }
    }

    private fun message(remote: IMAPFolder, location: ImapLocation): Message? =
        if (remote.uidValidity == location.validity) remote.getMessageByUID(location.uid) else null

    /** Reads the structure with [block], or downloads the whole message when the server describes it wrongly. */
    private fun <T> structured(message: Message, block: (Message) -> T): T = try { block(message) } catch (exception: MessagingException) {
        if (failure(exception, connecting = false) == MailFailure.Network) throw exception
        block(MimeMessage(message as MimeMessage))
    }

    suspend fun loadMessage(mail: Mail): Mail = connected { store ->
        withMessage(store, mail.id, ServerFolder.READ_ONLY) { remote, message ->
            val summary = summaries(remote, mail.folder, listOf(message)).firstOrNull() ?: throw MailProviderException(MailFailure.Rejected)
            val (plain, html) = structured(message) { source ->
                val texts = leaves(source).map { it.second }.filterNot(::isAttachment)
                texts.find { it.isMimeType("text/plain") }?.let(::text) to texts.find { it.isMimeType("text/html") }?.let(::text)
            }
            val full = summary.copy(body = plain ?: html?.let { Jsoup.parse(it).wholeText() }.orEmpty(), htmlBody = html)
            // Drafts keep recipients as typed, which may not be complete addresses yet.
            if (mail.folder == Folder.Drafts) full.copy(recipient = header(message, "To"), cc = header(message, "Cc"), bcc = header(message, "Bcc")) else full
        }
    }

    private fun header(message: Message, name: String): String =
        message.getHeader(name)?.joinToString(", ")?.let { decoded(MimeUtility.unfold(it)) }.orEmpty()

    private fun decoded(value: String): String = try { MimeUtility.decodeText(value) } catch (_: UnsupportedEncodingException) { value }

    /** Unknown or malformed charsets fall back to UTF-8. */
    private fun text(part: Part): String {
        val charset = try {
            Charset.forName(MimeUtility.javaCharset(ContentType(part.contentType).getParameter("charset") ?: "UTF-8"))
        } catch (_: ParseException) { Charsets.UTF_8 } catch (_: IllegalArgumentException) { Charsets.UTF_8 }
        return part.inputStream.use { it.readLimited(MAX_TEXT) }.toString(charset)
    }

    /** Parts that contain no others, with their position such as `2.1`; attached messages are not opened. */
    private fun leaves(part: Part, path: String = "", depth: Int = 0): List<Pair<String, Part>> {
        if (depth > 64) throw MailProviderException(MailFailure.InvalidResponse)
        if (!part.isMimeType("multipart/*")) return listOf(path to part)
        val parts = part.content as? Multipart ?: throw MessagingException("Unreadable multipart")
        return (0 until parts.count).flatMap { leaves(parts.getBodyPart(it), if (path.isEmpty()) "${it + 1}" else "$path.${it + 1}", depth + 1) }
    }

    private fun isAttachment(part: Part): Boolean =
        !part.fileName.isNullOrBlank() || part.disposition.equals(Part.ATTACHMENT, true) || !part.isMimeType("text/*")

    suspend fun loadAttachments(mail: Mail): List<MailAttachment> = connected { store ->
        withMessage(store, mail.id, ServerFolder.READ_ONLY) { _, message -> structured(message, ::attachments) }
    }

    private fun attachments(message: Message): List<MailAttachment> = leaves(message).filter { (_, part) -> isAttachment(part) }.map { (path, part) ->
        val type = part.contentType.substringBefore(';').trim().lowercase()
        val encoded = part.size.toLong().takeIf { it >= 0 }
        MailAttachment(
            path, part.fileName?.let(::decoded)?.ifBlank { null } ?: if (type == "message/rfc822") "message.eml" else "attachment", type,
            // The server reports the encoded size: Base64 lines hold 57 bytes in 78 characters.
            size = if (part.getHeader("Content-Transfer-Encoding")?.firstOrNull()?.trim().equals("base64", true)) encoded?.let { it * 57 / 78 } else encoded,
            contentId = contentId(part.getHeader("Content-ID")?.firstOrNull()),
        )
    }

    suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File) = connected { store ->
        withMessage(store, mail.id, ServerFolder.READ_ONLY) { _, message -> structured(message) { download(it, attachment.id, destination) } }
    }

    private fun download(message: Message, path: String, destination: File) {
        val part = leaves(message).find { it.first == path }?.second ?: throw MailProviderException(MailFailure.InvalidResponse)
        part.inputStream.use { input -> destination.outputStream().use { input.copyTo(it) } }
    }

    suspend fun setRead(id: String, read: Boolean) = setFlag(id, Flags.Flag.SEEN, read)
    suspend fun setStarred(id: String, starred: Boolean) = setFlag(id, Flags.Flag.FLAGGED, starred)
    private suspend fun setFlag(id: String, flag: Flags.Flag, value: Boolean) = connected { store ->
        withMessage(store, id, ServerFolder.READ_WRITE) { _, message -> message.setFlag(flag, value) }
    }

    /** Without MOVE and UIDPLUS a move is refused: a plain EXPUNGE would also delete what other clients marked. */
    suspend fun move(id: String, destination: Folder) = connected { store ->
        val target = store.getFolder(serverName(store, destination)) as IMAPFolder
        withMessage(store, id, ServerFolder.READ_WRITE) { remote, message ->
            val messages = arrayOf(message)
            val messageId = message.getHeader("Message-ID")?.firstOrNull()
            val uidPlus = store.hasCapability("UIDPLUS")
            val moved: AppendUID? = when {
                store.hasCapability("MOVE") -> if (uidPlus) remote.moveUIDMessages(messages, target)?.firstOrNull() else { remote.moveMessages(messages, target); null }
                uidPlus -> remote.copyUIDMessages(messages, target)?.firstOrNull().also {
                    message.setFlag(Flags.Flag.DELETED, true)
                    remote.expunge(messages)
                }
                else -> throw MailProviderException(MailFailure.Rejected)
            }
            moved?.let { ImapLocation(target.fullName, it.uidvalidity, it.uid) } to messageId
        }.let { (location, messageId) ->
            // Without the new UID the message gets a new ID at the next sync.
            (location ?: messageId?.let { find(store, target.fullName, it) })?.let { relocate(id, it) }
        }
    }

    private fun find(store: IMAPStore, folder: String, messageId: String): ImapLocation? = opened(store, folder, ServerFolder.READ_ONLY) { remote ->
        matches(remote, HeaderTerm("Message-ID", messageId)).keys.maxOrNull()?.let { ImapLocation(folder, remote.uidValidity, it) }
    }

    // Drafts and sending

    private fun append(store: IMAPStore, folder: String, message: MimeMessage): ImapLocation {
        val appended = (store.getFolder(folder) as IMAPFolder).appendUIDMessages(arrayOf<Message>(message))?.firstOrNull()
        return appended?.let { ImapLocation(folder, it.uidvalidity, it.uid) }
            ?: find(store, folder, message.messageID) ?: throw MailProviderException(MailFailure.InvalidResponse)
    }

    /** Messages cannot be edited, so a new copy replaces draft [id]; returns the new copy's ID. */
    suspend fun saveDraft(id: String?, draft: Draft): String = connected { store ->
        val mime = draftMime(credentials.address, draft, reference(store, id, draft))
        val message = MimeMessage(Session.getInstance(Properties()), ByteArrayInputStream(mime)).apply {
            setFlag(Flags.Flag.DRAFT, true)
            setFlag(Flags.Flag.SEEN, true)
        }
        val saved = id(append(store, serverNameOrCreate(store, Folder.Drafts, "Drafts"), message))
        try { id?.let { delete(store, it) } } catch (_: MessagingException) {
            // The new copy is safe; failing here would hide its ID and add another one at every autosave.
        }
        saved
    }

    suspend fun deleteDraft(id: String) = connected { delete(it, id) }

    /** Without UIDPLUS the message stays marked as deleted, which hides it here. */
    private fun delete(store: IMAPStore, id: String) {
        val location = locate(id)
        opened(store, location.folder, ServerFolder.READ_WRITE) { remote ->
            val message = message(remote, location) ?: return@opened
            message.setFlag(Flags.Flag.DELETED, true)
            if (store.hasCapability("UIDPLUS")) remote.expunge(arrayOf(message))
        }
    }

    /** The thread's Message-IDs up to the message being answered, or those already in the stored draft [draftId]. */
    private fun reference(store: IMAPStore, draftId: String?, draft: Draft): String? {
        val source = draft.source
        return withMessage(store, source?.id ?: draftId ?: return null, ServerFolder.READ_ONLY) { _, message ->
            val thread = messageIds(message, "References").ifEmpty { messageIds(message, "In-Reply-To") }
            (if (source == null) thread else thread + messageIds(message, "Message-ID").take(1)).joinToString(" ").ifEmpty { null }
        }
    }

    /**
     * Sends [draft] once, then files it in Sent and deletes draft [draftId]. Returns false when only that filing failed:
     * the message is already on its way, so it must not look unsent.
     */
    suspend fun send(draftId: String?, draft: Draft, staged: StagedAttachments): Boolean {
        val (reference, forwarded) = connected { store -> reference(store, draftId, draft) to forwardedFiles(store, draft, staged.directory) }
        val mime = File(staged.directory, "message.eml")
        withContext(Dispatchers.IO) {
            outgoingMime(credentials.address, draft, reference, staged.files + forwarded, mime)
            submit(mime)
        }
        return try {
            connected { store ->
                saveSentCopy(store, mime)
                draftId?.let { delete(store, it) }
            }
            true
        } catch (_: MailProviderException) { false }
    }

    private fun forwardedFiles(store: IMAPStore, draft: Draft, directory: File): List<OutgoingFile> {
        val source = draft.source?.takeIf { it.kind == DraftKind.Forward } ?: return emptyList()
        return withMessage(store, source.id, ServerFolder.READ_ONLY) { _, message ->
            structured(message) { original ->
                attachments(original).mapIndexed { index, attachment ->
                    val file = File(directory, "forwarded-$index")
                    download(original, attachment.id, file)
                    OutgoingFile(attachment.name, attachment.contentType, file)
                }
            }
        }
    }

    private fun openTransport(): SMTPTransport {
        val transport = session("smtp", credentials.smtp, SEND_TIMEOUT_MS).getTransport("smtp") as SMTPTransport
        mapped(connecting = true) { transport.connect(credentials.smtp.host, credentials.smtp.port, credentials.username, credentials.password) }
        return transport
    }

    private fun SMTPTransport.closeQuietly() = try { close() } catch (_: MessagingException) { /* The server already answered. */ }

    /** Signs in to the SMTP server without sending anything. */
    suspend fun verifySending() = withContext(Dispatchers.IO) { openTransport().closeQuietly() }

    /** JavaMail leaves Bcc out of the transferred message. */
    private fun submit(mime: File) {
        val transport = openTransport()
        try {
            val limit = transport.getExtensionParameter("SIZE")?.trim()?.toLongOrNull() ?: 0
            if (limit > 0 && mime.length() > limit) throw MailProviderException(MailFailure.AttachmentTooLarge)
            parsed(mime) { transport.sendMessage(it, it.allRecipients) }
        } catch (exception: MessagingException) {
            val code = (exception as? SMTPSendFailedException)?.returnCode
            throw MailProviderException(when {
                code == 552 || code == 523 -> MailFailure.AttachmentTooLarge
                // The connection broke before the final answer.
                code == -1 || exception.chain().any { it is IOException } -> MailFailure.SendUncertain
                else -> MailFailure.Rejected
            }, exception)
        } finally { transport.closeQuietly() }
    }

    private fun <T> parsed(mime: File, block: (MimeMessage) -> T): T =
        SharedFileInputStream(mime).use { block(MimeMessage(Session.getInstance(Properties()), it)) }

    /** Some servers file sent messages themselves. */
    private fun saveSentCopy(store: IMAPStore, mime: File) = parsed(mime) { message ->
        val sent = serverNameOrCreate(store, Folder.Sent, "Sent")
        if (find(store, sent, message.messageID) == null) {
            message.setFlag(Flags.Flag.SEEN, true)
            append(store, sent, message)
        }
    }

    // Realtime

    /**
     * Calls [onChange] once connected and after every change in Inbox, until the connection ends; the caller reconnects.
     * Returns false when the server does not support IDLE. Uses its own connection.
     */
    suspend fun watchInbox(onChange: suspend () -> Unit): Boolean = withContext(Dispatchers.IO) {
        val store = openStore(IDLE_TIMEOUT_MS)
        try {
            if (!mapped(connecting = false) { store.hasCapability("IDLE") }) return@withContext false
            val inbox = mapped(connecting = false) { (store.getFolder("INBOX") as IMAPFolder).apply { open(ServerFolder.READ_ONLY) } }
            var changed = false
            inbox.addMessageCountListener(object : MessageCountListener {
                override fun messagesAdded(event: MessageCountEvent) { changed = true }
                override fun messagesRemoved(event: MessageCountEvent) { changed = true }
            })
            inbox.addMessageChangedListener(MessageChangedListener { changed = true })
            coroutineScope {
                // Closing the folder is the only way to interrupt a blocked IDLE.
                val closer = launch { try { awaitCancellation() } finally { closeFolder(inbox) } }
                val started = System.nanoTime()
                try {
                    while (true) {
                        changed = false
                        onChange()
                        while (!changed) {
                            currentCoroutineContext().ensureActive()
                            inbox.idle(true)
                        }
                    }
                } catch (exception: MessagingException) {
                    currentCoroutineContext().ensureActive()
                    // Servers and read timeouts end long connections; one that fails at once needs the caller's backoff.
                    if (exception !is FolderClosedException || System.nanoTime() - started < MIN_WATCH_NS) {
                        throw MailProviderException(failure(exception, connecting = false), exception)
                    }
                } catch (exception: IllegalStateException) {
                    // The folder was closed between two IDLE commands.
                    currentCoroutineContext().ensureActive()
                    throw MailProviderException(MailFailure.Network, exception)
                } finally { closer.cancel() }
            }
            true
        } finally {
            try { store.close() } catch (_: MessagingException) { /* The connection was already lost. */ }
        }
    }

    private fun closeFolder(folder: IMAPFolder) {
        try { if (folder.isOpen) folder.close(false) } catch (_: MessagingException) { /* The connection was already lost. */ }
        catch (_: IllegalStateException) { /* Closed meanwhile. */ }
    }

    // Message IDs

    /** IDs encode the original location, so cached messages remain usable after a restart. */
    private fun id(location: ImapLocation): String = ids[location]
        ?: "${Base64.getUrlEncoder().withoutPadding().encodeToString(location.folder.toByteArray())}:${location.validity}:${location.uid}"

    private fun locate(id: String): ImapLocation = locations[id] ?: try {
        val (folder, validity, uid) = id.split(':').also { if (it.size != 3) throw MailProviderException(MailFailure.Rejected) }
        ImapLocation(String(Base64.getUrlDecoder().decode(folder)), validity.toLong(), uid.toLong())
    } catch (exception: IllegalArgumentException) { throw MailProviderException(MailFailure.Rejected, exception) }

    private fun relocate(id: String, location: ImapLocation) {
        ids.remove(locate(id))
        locations[id] = location
        ids[location] = id
    }

    // Errors

    private inline fun <T> mapped(connecting: Boolean, block: () -> T): T = try { block() }
    catch (exception: MessagingException) { throw MailProviderException(failure(exception, connecting), exception) }
    catch (exception: IOException) { throw MailProviderException(MailFailure.Network, exception) }

    private fun failure(exception: MessagingException, connecting: Boolean): MailFailure {
        val chain = exception.chain()
        return when {
            exception is AuthenticationFailedException -> MailFailure.Authentication
            chain.any { it is SSLHandshakeException || (connecting && it is SSLException) || insecureMessages.any { text -> it.message?.contains(text) == true } } ->
                MailFailure.InsecureConnection
            exception is FolderClosedException || exception is StoreClosedException || chain.any { it is IOException } -> MailFailure.Network
            else -> MailFailure.Rejected
        }
    }

    private fun Throwable.chain(): List<Throwable> = generateSequence(this) { it.cause }.take(16).toList()

    private companion object {
        const val PAGE = 100
        const val SEARCH_PAGE = 50
        /** More new messages than this reload the folder's first page instead. */
        const val MAX_CHANGES = 200
        const val MAX_TEXT = 16 * 1024 * 1024
        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 30_000
        const val SEND_TIMEOUT_MS = 120_000
        const val LINGER_MS = 30_000L
        /** Below common NAT timeouts; a lost connection is noticed after this long. */
        const val IDLE_TIMEOUT_MS = 9 * 60 * 1000
        const val MIN_WATCH_NS = 60_000_000_000L

        /** JavaMail reports these only as text. */
        val insecureMessages = listOf("STARTTLS is required", "STARTTLS required", "Can't verify identity of server")

        val specialUse = mapOf("\\Sent" to Folder.Sent, "\\Drafts" to Folder.Drafts, "\\Junk" to Folder.Junk, "\\Trash" to Folder.Trash, "\\Archive" to Folder.Archive)

        /** For servers without special-use flags, in English and Italian. */
        val commonNames = mapOf(
            Folder.Sent to setOf("sent", "sent items", "sent messages", "sent mail", "inviata", "posta inviata"),
            Folder.Drafts to setOf("drafts", "draft", "bozze"),
            Folder.Junk to setOf("junk", "spam", "junk e-mail", "junk email", "posta indesiderata"),
            Folder.Trash to setOf("trash", "deleted items", "deleted messages", "cestino", "posta eliminata"),
            Folder.Archive to setOf("archive", "archives", "archivio"),
        )
    }
}
