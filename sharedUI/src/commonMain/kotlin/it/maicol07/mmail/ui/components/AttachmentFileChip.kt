package it.maicol07.mmail.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.MailAttachment
import it.maicol07.mmail.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
expect fun attachmentSizeLabel(size: Long): String

@Composable
fun AttachmentFileChip(file: MailAttachment, busy: Boolean, onOpen: () -> Unit, onSave: () -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier) {
    var menu by remember(file.id) { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        AssistChip(
            onClick = onOpen, enabled = !busy && file.downloadable,
            label = {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(file.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(file.contentType.ifBlank { "application/octet-stream" }, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(file.size?.let { attachmentSizeLabel(it) } ?: stringResource(Res.string.attachment_size_unknown), style = MaterialTheme.typography.bodySmall,
                            maxLines = 1)
                    }
                    if (!file.downloadable) Text(stringResource(Res.string.attachment_unsupported), style = MaterialTheme.typography.bodySmall)
                }
            },
            leadingIcon = { Icon(Icons.AttachFileW500Rounded, null, Modifier.size(18.dp)) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        )
        Box {
            IconButton(onClick = { menu = true }, enabled = !busy && file.downloadable, modifier = Modifier.size(48.dp)) {
                Icon(Icons.MoreVertW500Rounded, stringResource(Res.string.attachment_actions, file.name))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(Res.string.attachment_open)) }, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text(stringResource(Res.string.attachment_save)) }, onClick = { menu = false; onSave() })
                DropdownMenuItem(text = { Text(stringResource(Res.string.attachment_share)) }, onClick = { menu = false; onShare() })
            }
        }
    }
}
