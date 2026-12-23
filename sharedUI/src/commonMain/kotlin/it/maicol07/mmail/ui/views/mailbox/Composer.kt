package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.AttachFileW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.CloseW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.DeleteW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.DescriptionW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.ExpandMoreW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.SendW500Rounded
import it.maicol07.mmail.data.Contact
import it.maicol07.mmail.data.Draft
import it.maicol07.mmail.data.DraftKind
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.OutgoingAttachment
import it.maicol07.mmail.data.insertMention
import it.maicol07.mmail.data.isValidRecipient
import it.maicol07.mmail.data.mentionQuery
import it.maicol07.mmail.data.recipientAddresses
import it.maicol07.mmail.data.splitRecipients
import it.maicol07.mmail.data.withRecipient
import it.maicol07.mmail.rememberAttachmentPicker
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.ErrorCard
import it.maicol07.mmail.ui.components.HtmlEditor
import it.maicol07.mmail.ui.components.HtmlEditorState
import it.maicol07.mmail.ui.components.HtmlEditorToolbar
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.attachmentSizeLabel
import kotlinx.coroutines.flow.Flow
import org.jetbrains.compose.resources.stringResource

private enum class ComposerField { Recipient, Cc, Bcc, Subject, Body }

/** The sending account, which the user can change through [onSelect] when there are [alternatives]. */
class MailSender(val accountId: String?, val address: String, val alternatives: List<MailAccount>, val onSelect: (String) -> Unit)

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun Composer(
    draft: Draft, onDraft: (Draft) -> Unit,
    /** Receives HTML edits, which can arrive before the previous [onDraft] is recomposed and must not replace other fields. */
    onHtmlBody: (html: String, text: String) -> Unit,
    from: MailSender,
    attachments: List<OutgoingAttachment>, onAttach: (List<OutgoingAttachment>) -> Unit, onRemoveAttachment: (OutgoingAttachment) -> Unit,
    onClose: () -> Unit, onSend: () -> Unit,
    error: String?,
    onDismissError: () -> Unit,
    enabled: Boolean,
    draftNotice: String,
    /** What happens to content the editor does not show, such as forwarded attachments. */
    contentNotice: String?,
    onDiscard: () -> Unit,
    searchContacts: (String) -> Flow<List<Contact>>,
    showImages: Boolean,
) {
    val pickAttachments = rememberAttachmentPicker(onAttach)
    var showCopies by rememberSaveable { mutableStateOf(draft.cc.isNotBlank() || draft.bcc.isNotBlank()) }
    var confirmingDiscard by remember { mutableStateOf(false) }
    // The last focused field, so moving the focus to its suggestions keeps them open.
    var activeField by rememberSaveable { mutableStateOf<ComposerField?>(null) }
    var editedBody by remember { mutableStateOf(TextFieldValue(draft.body)) }
    val body = if (editedBody.text == draft.body) editedBody else TextFieldValue(draft.body)
    val editor = remember { HtmlEditorState() }
    val mention = when {
        !enabled || activeField != ComposerField.Body -> null
        draft.htmlBody != null -> editor.mention
        body.selection.collapsed -> mentionQuery(body.text, body.selection.start)
        else -> null
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MailAction(Icons.CloseW500Rounded, stringResource(Res.string.close), onClose)
                    Text(
                        stringResource(when (draft.source?.kind) {
                            null -> Res.string.new_message
                            DraftKind.Reply -> Res.string.reply
                            DraftKind.ReplyAll -> Res.string.reply_all
                            DraftKind.Forward -> Res.string.forward
                        }),
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    if (enabled) MailAction(Icons.DeleteW500Rounded, stringResource(Res.string.discard_draft), { confirmingDiscard = true })
                    Button(
                        shapes = ButtonDefaults.shapes(),
                        onClick = onSend, enabled = enabled && draft.isSendable,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.SendW500Rounded, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(Res.string.send_message))
                    }
                }
                // Uploading attachments can take a while.
                if (!enabled) LinearProgressIndicator(Modifier.fillMaxWidth())
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val fieldColors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent, errorContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                    )
                    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                        Column {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(Res.string.from), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SenderChip(from, enabled)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            RecipientField(
                                draft.recipient, { onDraft(draft.copy(recipient = it)) }, stringResource(Res.string.recipient), enabled, fieldColors,
                                activeField == ComposerField.Recipient, { activeField = ComposerField.Recipient }, searchContacts,
                                trailingIcon = if (showCopies) null else {
                                    {
                                        TextButton({ showCopies = true }, enabled = enabled, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(Res.string.add_copies))
                                        }
                                    }
                                },
                            )
                            if (showCopies) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                RecipientField(
                                    draft.cc, { onDraft(draft.copy(cc = it)) }, stringResource(Res.string.cc), enabled, fieldColors,
                                    activeField == ComposerField.Cc, { activeField = ComposerField.Cc }, searchContacts,
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                RecipientField(
                                    draft.bcc, { onDraft(draft.copy(bcc = it)) }, stringResource(Res.string.bcc), enabled, fieldColors,
                                    activeField == ComposerField.Bcc, { activeField = ComposerField.Bcc }, searchContacts,
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TextField(
                                value = draft.subject, onValueChange = { onDraft(draft.copy(subject = it)) }, label = { Text(stringResource(Res.string.subject)) },
                                modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) activeField = ComposerField.Subject },
                                singleLine = true, enabled = enabled, colors = fieldColors,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            attachments.forEach { AttachmentRow(it, enabled, onRemove = { onRemoveAttachment(it) }) }
                            TextButton(
                                onClick = pickAttachments, enabled = enabled, shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.AttachFileW500Rounded, null, Modifier.size(ButtonDefaults.IconSize))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(Res.string.attach_files))
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            // The editor reads its content only when it opens, and another sender brings another signature.
                            if (draft.htmlBody != null) key(from.accountId) { HtmlEditor(
                                draft.htmlBody, onChange = onHtmlBody, state = editor,
                                placeholder = stringResource(Res.string.body), images = showImages, enabled = enabled,
                                onFocus = { activeField = ComposerField.Body }, modifier = Modifier.fillMaxWidth(),
                            ) } else TextField(
                                value = body, onValueChange = { editedBody = it; if (it.text != draft.body) onDraft(draft.copy(body = it.text)) },
                                placeholder = { Text(stringResource(Res.string.body)) },
                                modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) activeField = ComposerField.Body }, minLines = 10, enabled = enabled, colors = fieldColors,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(draftNotice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (attachments.isNotEmpty()) Text(stringResource(Res.string.attachments_upload_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        contentNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Text(stringResource(Res.string.send_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        error?.let { ErrorCard(it, onDismissError, Modifier.padding(top = 8.dp)) }
                    }
                }
                // Outside the scrolling content, so mentions stay visible above the keyboard in a long message.
                if (mention != null) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    ContactSuggestions(mention, emptyList(), searchContacts, onSelect = { contact ->
                        if (draft.htmlBody != null) {
                            editor.completeMention(contact.name.ifBlank { contact.address })
                            onDraft(draft.withRecipient(contact.address))
                            return@ContactSuggestions
                        }
                        val (text, cursor) = insertMention(body.text, body.selection.start, contact)
                        editedBody = TextFieldValue(text, TextRange(cursor))
                        onDraft(draft.copy(body = text).withRecipient(contact.address))
                    })
                }
                if (draft.htmlBody != null && activeField == ComposerField.Body) HtmlEditorToolbar(editor, enabled)
            }
        }
        if (confirmingDiscard) AlertDialog(
            onDismissRequest = { confirmingDiscard = false },
            icon = { Icon(Icons.DeleteW500Rounded, null) },
            title = { Text(stringResource(Res.string.discard_draft)) },
            text = { Text(stringResource(Res.string.discard_draft_confirm)) },
            confirmButton = { TextButton({ confirmingDiscard = false; onDiscard() }) { Text(stringResource(Res.string.discard)) } },
            dismissButton = { TextButton({ confirmingDiscard = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}

@Composable
private fun SenderChip(from: MailSender, enabled: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val selectable = enabled && from.alternatives.isNotEmpty()
    val label: @Composable (Modifier) -> Unit = {
        Text(from.address, it, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (!selectable) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        label(Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
    } else Box {
        Surface(onClick = { expanded = true }, shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                label(Modifier.weight(1f, fill = false))
                Icon(Icons.ExpandMoreW500Rounded, null, Modifier.padding(start = 4.dp).size(18.dp))
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            from.alternatives.forEach { account ->
                DropdownMenuItem(text = { Text(account.address) }, onClick = { expanded = false; from.onSelect(account.id) })
            }
        }
    }
}

/** Shows completed recipients as chips before the text being typed; [value] holds both, separated by commas. */
@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
private fun RecipientField(
    value: String, onValueChange: (String) -> Unit, label: String, enabled: Boolean, colors: TextFieldColors,
    active: Boolean, onActive: () -> Unit, searchContacts: (String) -> Flow<List<Contact>>,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    var edited by rememberSaveable { mutableStateOf("") }
    // Text that no longer ends the value was completed elsewhere, such as by a mention.
    val text = if (edited.isNotBlank() && value.endsWith(edited)) edited else ""
    val recipients = recipientAddresses(value.removeSuffix(text))
    val change: (List<String>, String) -> Unit = { completed, typed ->
        edited = typed
        onValueChange((completed.distinctBy { it.lowercase() } + listOf(typed).filter { it.isNotBlank() }).joinToString(", "))
    }
    val invalid = recipients.any { !isValidRecipient(it) } || !active && text.isNotBlank() && !isValidRecipient(text)
    val invalidLabel = stringResource(Res.string.invalid_recipient)
    val interactions = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    Column {
        BasicTextField(
            value = text,
            onValueChange = { typed ->
                val (completed, rest) = splitRecipients(typed)
                change(recipients + completed, rest)
            },
            modifier = Modifier.fillMaxWidth()
                .semantics { if (invalid) error(invalidLabel) }
                .onFocusChanged {
                    if (it.isFocused) onActive() else if (focused && isValidRecipient(text)) change(recipients + text.trim(), "")
                    focused = it.isFocused
                }
                .onPreviewKeyEvent {
                    val removes = it.key == Key.Backspace && it.type == KeyEventType.KeyDown && text.isEmpty() && recipients.isNotEmpty()
                    if (removes) change(recipients.dropLast(1), "")
                    removes
                },
            enabled = enabled, singleLine = true, interactionSource = interactions,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            decorationBox = { input ->
                TextFieldDefaults.DecorationBox(
                    value = value, enabled = enabled, singleLine = false, visualTransformation = VisualTransformation.None,
                    interactionSource = interactions, isError = invalid, colors = colors,
                    label = { Text(label) }, trailingIcon = trailingIcon,
                    supportingText = if (invalid) { { Text(invalidLabel) } } else null,
                    innerTextField = {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                            recipients.forEach { address ->
                                RecipientChip(address, enabled, onRemove = { change(recipients - address, text) })
                            }
                            Box(Modifier.weight(1f).widthIn(min = 96.dp)) { input() }
                        }
                    },
                )
            },
        )
        if (enabled && active && text.isNotBlank()) {
            ContactSuggestions(text, recipients, searchContacts, onSelect = { change(recipients + it.address, "") })
        }
    }
}

@Composable
private fun RecipientChip(address: String, enabled: Boolean, onRemove: () -> Unit) {
    val colors = if (isValidRecipient(address)) InputChipDefaults.inputChipColors() else InputChipDefaults.inputChipColors(
        labelColor = MaterialTheme.colorScheme.error, trailingIconColor = MaterialTheme.colorScheme.error,
    )
    InputChip(
        selected = false, onClick = onRemove, enabled = enabled, colors = colors, modifier = Modifier.heightIn(min = 48.dp),
        label = { Text(address, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = { Icon(Icons.CloseW500Rounded, stringResource(Res.string.attachment_remove_file, address), Modifier.size(InputChipDefaults.IconSize)) },
    )
}

/** Contacts matching [query], without the addresses in [excluded]. */
@Composable
private fun ContactSuggestions(query: String, excluded: List<String>, search: (String) -> Flow<List<Contact>>, onSelect: (Contact) -> Unit) {
    val contacts by produceState(emptyList<Contact>(), query) { search(query).collect { value = it } }
    val shown = contacts.filter { contact -> excluded.none { it.equals(contact.address, ignoreCase = true) } }
    val title = stringResource(Res.string.suggested_contacts)
    // The pane title announces the suggestions once, when the first ones appear.
    Column(Modifier.fillMaxWidth().semantics { if (shown.isNotEmpty()) paneTitle = title }.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
        shown.forEachIndexed { index, contact ->
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onSelect(contact) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val name = contact.name.ifBlank { contact.address }
                SenderAvatar(name, index, address = contact.address, size = 36.dp)
                Column {
                    Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (contact.name.isNotBlank()) Text(
                        contact.address, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun AttachmentRow(attachment: OutgoingAttachment, enabled: Boolean, onRemove: () -> Unit) {
    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.DescriptionW500Rounded, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(attachment.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                attachment.size?.let { attachmentSizeLabel(it) } ?: stringResource(Res.string.attachment_size_unknown),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onRemove, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
            Icon(Icons.CloseW500Rounded, stringResource(Res.string.attachment_remove_file, attachment.name))
        }
    }
}
