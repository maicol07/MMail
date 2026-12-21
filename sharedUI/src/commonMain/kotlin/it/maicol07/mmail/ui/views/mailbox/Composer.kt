package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import it.maicol07.mmail.data.OutgoingAttachment
import it.maicol07.mmail.data.isValidRecipient
import it.maicol07.mmail.rememberAttachmentPicker
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.ErrorCard
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.attachmentSizeLabel
import org.jetbrains.compose.resources.stringResource

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun Composer(
    recipient: String, subject: String, body: String,
    from: String, replying: Boolean,
    onRecipient: (String) -> Unit, onSubject: (String) -> Unit, onBody: (String) -> Unit,
    attachments: List<OutgoingAttachment>, onAttach: (List<OutgoingAttachment>) -> Unit, onRemoveAttachment: (OutgoingAttachment) -> Unit,
    onClose: () -> Unit, onSend: () -> Unit,
    error: String?,
    onDismissError: () -> Unit,
    enabled: Boolean,
    draftNotice: String,
    /** Shown when editing would drop formatting the server draft has. */
    formattingNotice: String?,
    onDiscard: () -> Unit,
) {
    val pickAttachments = rememberAttachmentPicker(onAttach)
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
                        stringResource(if (replying) Res.string.reply else Res.string.new_message),
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                    )
                    if (enabled) MailAction(Icons.DeleteW500Rounded, stringResource(Res.string.discard_draft), { confirmingDiscard = true })
                    Button(
                        shapes = ButtonDefaults.shapes(),
                        onClick = onSend, enabled = enabled && isValidRecipient(recipient) && subject.isNotBlank() && body.isNotBlank(),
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
                            TextField(
                                value = recipient, onValueChange = onRecipient, label = { Text(stringResource(Res.string.recipient)) },
                                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = enabled, colors = fieldColors,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                isError = recipient.isNotBlank() && !isValidRecipient(recipient),
                                supportingText = if (recipient.isNotBlank() && !isValidRecipient(recipient)) {
                                    { Text(stringResource(Res.string.invalid_recipient)) }
                                } else null,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TextField(
                                value = subject, onValueChange = onSubject, label = { Text(stringResource(Res.string.subject)) },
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
                                value = body, onValueChange = onBody, placeholder = { Text(stringResource(Res.string.body)) },
                                modifier = Modifier.fillMaxWidth(), minLines = 10, enabled = enabled, colors = fieldColors,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(draftNotice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (attachments.isNotEmpty()) Text(stringResource(Res.string.attachments_upload_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        formattingNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
