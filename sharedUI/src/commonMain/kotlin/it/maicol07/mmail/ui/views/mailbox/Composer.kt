package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.AttachFileW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.CloseW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.DeleteW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.DescriptionW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.SendW500Rounded
import it.maicol07.mmail.data.Draft
import it.maicol07.mmail.data.DraftKind
import it.maicol07.mmail.data.OutgoingAttachment
import it.maicol07.mmail.data.areValidRecipients
import it.maicol07.mmail.rememberAttachmentPicker
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.ErrorCard
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.attachmentSizeLabel
import org.jetbrains.compose.resources.stringResource

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun Composer(
    draft: Draft, onDraft: (Draft) -> Unit,
    from: String,
    attachments: List<OutgoingAttachment>, onAttach: (List<OutgoingAttachment>) -> Unit, onRemoveAttachment: (OutgoingAttachment) -> Unit,
    onClose: () -> Unit, onSend: () -> Unit,
    error: String?,
    onDismissError: () -> Unit,
    enabled: Boolean,
    draftNotice: String,
    /** What happens to content the editor does not show, such as formatting or forwarded attachments. */
    contentNotice: String?,
    onDiscard: () -> Unit,
) {
    val pickAttachments = rememberAttachmentPicker(onAttach)
    var showCopies by rememberSaveable { mutableStateOf(draft.cc.isNotBlank() || draft.bcc.isNotBlank()) }
    var confirmingDiscard by remember { mutableStateOf(false) }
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
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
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
                                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Text(
                                        from, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            RecipientField(
                                draft.recipient, { onDraft(draft.copy(recipient = it)) }, stringResource(Res.string.recipient), enabled, fieldColors,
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
                                RecipientField(draft.cc, { onDraft(draft.copy(cc = it)) }, stringResource(Res.string.cc), enabled, fieldColors)
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                RecipientField(draft.bcc, { onDraft(draft.copy(bcc = it)) }, stringResource(Res.string.bcc), enabled, fieldColors)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TextField(
                                value = draft.subject, onValueChange = { onDraft(draft.copy(subject = it)) }, label = { Text(stringResource(Res.string.subject)) },
                                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = enabled, colors = fieldColors,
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
                            TextField(
                                value = draft.body, onValueChange = { onDraft(draft.copy(body = it)) }, placeholder = { Text(stringResource(Res.string.body)) },
                                modifier = Modifier.fillMaxWidth(), minLines = 10, enabled = enabled, colors = fieldColors,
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
private fun RecipientField(
    value: String, onValueChange: (String) -> Unit, label: String, enabled: Boolean, colors: TextFieldColors,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val invalid = value.isNotBlank() && !areValidRecipients(value)
    TextField(
        value = value, onValueChange = onValueChange, label = { Text(label) }, trailingIcon = trailingIcon,
        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = enabled, colors = colors,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), isError = invalid,
        supportingText = if (invalid) { { Text(stringResource(Res.string.invalid_recipient)) } } else null,
    )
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
