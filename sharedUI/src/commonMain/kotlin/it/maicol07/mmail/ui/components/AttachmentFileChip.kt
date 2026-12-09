package it.maicol07.mmail.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun AttachmentFileChip(file: MailAttachment, busy: Boolean, onOpen: () -> Unit, onSave: () -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier) {
    val enabled = !busy && file.downloadable
    val type = file.name.substringAfterLast('.', "").uppercase().ifBlank { file.contentType.ifBlank { "application/octet-stream" } }
    val pdf = file.contentType == "application/pdf" || type == "PDF"
    Surface(
        onClick = onOpen, enabled = enabled, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(12.dp), modifier = Modifier.size(48.dp),
                color = if (pdf) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
            ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.DescriptionW500Rounded, null) } }
            Column(Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    type + " · " + (file.size?.let { attachmentSizeLabel(it) } ?: stringResource(Res.string.attachment_size_unknown)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!file.downloadable) Text(stringResource(Res.string.attachment_unsupported), style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onSave, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                Icon(Icons.DownloadW500Rounded, stringResource(Res.string.attachment_save_file, file.name))
            }
            IconButton(onClick = onShare, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                Icon(Icons.ShareW500Rounded, stringResource(Res.string.attachment_share_file, file.name))
            }
        }
    }
}
