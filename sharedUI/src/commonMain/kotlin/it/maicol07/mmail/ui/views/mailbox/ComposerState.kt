package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import it.maicol07.mmail.data.*

private val attachmentsSaver = listSaver<List<OutgoingAttachment>, String>(
    save = { files -> files.flatMap { listOf(it.uri, it.name, it.contentType, it.size?.toString().orEmpty()) } },
    restore = { values -> values.chunked(4).map { (uri, name, type, size) -> OutgoingAttachment(uri, name, type, size.toLongOrNull()) } },
)

// Android limits the whole saved instance state to about 1 MB, which a quoted newsletter can exceed.
private const val MAX_SAVED_HTML = 50_000

private fun draftSaver(storage: ComposerStorage, accountId: () -> String) = listSaver<Draft, String?>(
    save = { draft ->
        val html = draft.htmlBody
        val key = if (html != null && html.length > MAX_SAVED_HTML) storage.stash(accountId(), html) else null
        listOf(draft.recipient, draft.subject, draft.body, draft.cc, draft.bcc, draft.source?.id, draft.source?.kind?.name, html.takeIf { key == null }, key, accountId())
    },
    restore = { values ->
        Draft(
            values[0]!!, values[1]!!, values[2]!!, values[5]?.let { DraftSource(it, DraftKind.valueOf(values[6]!!)) }, values[3]!!, values[4]!!,
            htmlBody = values[7] ?: values[8]?.let { storage.unstash(values[9]!!, it) },
        )
    },
)

/** The message being written. It survives rotation and process death. */
@Stable
internal class ComposerState(
    composing: MutableState<Boolean>, composedFrom: MutableState<String?>, fromId: State<String?>,
    draft: MutableState<Draft>, insertedBody: MutableState<String>, attachments: MutableState<List<OutgoingAttachment>>, draftId: MutableState<String?>,
) {
    var composing by composing
    /** Who sends the composed message while all accounts are shown. */
    var composedFrom by composedFrom
        private set
    val fromId by fromId
    var draft by draft
    // The signature a composition starts with does not count as written text.
    private var insertedBody by insertedBody
    var attachments by attachments
    // Survives process death so autosaves keep updating the same server draft.
    var draftId by draftId

    val written get() = !draft.isUntouched(insertedBody)
    val composed get() = written || attachments.isNotEmpty()

    fun start(from: String?, content: Draft) {
        draftId = null
        composedFrom = from
        draft = content
        insertedBody = if (content.source?.kind == DraftKind.Forward) "" else content.body
    }

    fun resume(from: String, resumed: Draft) {
        composedFrom = from
        draft = resumed
        insertedBody = ""
    }

    fun clear() {
        composing = false
        draft = Draft()
        attachments = emptyList()
        draftId = null
        composedFrom = null
        insertedBody = ""
    }

    fun changeSender(id: String, emptyDraft: () -> Draft) {
        // Text already written stays as it is, including the previous signature.
        if (Draft(body = draft.body).isUntouched(insertedBody)) {
            val content = emptyDraft()
            draft = draft.copy(body = content.body, htmlBody = content.htmlBody)
            insertedBody = content.body
        }
        composedFrom = id
    }
}

@Composable
internal fun rememberComposerState(storage: ComposerStorage, accountId: String?, allAccounts: Boolean): ComposerState {
    val composing = rememberSaveable { mutableStateOf(false) }
    val composedFrom = rememberSaveable { mutableStateOf<String?>(null) }
    val fromId = rememberUpdatedState(composedFrom.value.takeIf { allAccounts } ?: accountId)
    val draft = rememberSaveable(stateSaver = remember(storage) { draftSaver(storage) { fromId.value.orEmpty() } }) { mutableStateOf(Draft()) }
    val insertedBody = rememberSaveable { mutableStateOf("") }
    val attachments = rememberSaveable(stateSaver = attachmentsSaver) { mutableStateOf(emptyList()) }
    val draftId = rememberSaveable { mutableStateOf<String?>(null) }
    return remember { ComposerState(composing, composedFrom, fromId, draft, insertedBody, attachments, draftId) }
}
