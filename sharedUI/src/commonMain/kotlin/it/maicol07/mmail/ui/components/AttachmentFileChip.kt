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

/** Null means indeterminate: nothing received yet, or a size that is missing or was underestimated by the server. */
internal fun downloadFraction(bytes: Long, size: Long?): Float? = if (size != null && bytes in 1..size) bytes.toFloat() / size else null

/** [downloadedBytes] is null unless this file is being downloaded. */
@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun AttachmentFileChip(file: MailAttachment, busy: Boolean, downloadedBytes: Long?, onOpen: () -> Unit, onSave: () -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier) {
    val enabled = !busy && (file.downloadable || file.cloudLink)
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
            ) { Box(contentAlignment = Alignment.Center) { Icon(if (file.cloudLink) Icons.LinkW500Rounded else Icons.DescriptionW500Rounded, null) } }
            Column(Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    // The size of a link is that of its metadata, not of the file.
                    if (file.cloudLink) stringResource(Res.string.attachment_cloud_link) else type + " · " + (downloadedBytes?.let { attachmentSizeLabel(it) + " / " } ?: "") + (file.size?.let { attachmentSizeLabel(it) } ?: stringResource(Res.string.attachment_size_unknown)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (downloadedBytes != null) {
                    val fraction = downloadFraction(downloadedBytes, file.size)
                    val bar = Modifier.fillMaxWidth().padding(top = 8.dp)
                    if (fraction == null) LinearProgressIndicator(bar) else LinearProgressIndicator({ fraction }, bar)
                }
                if (!file.downloadable && !file.cloudLink) Text(stringResource(Res.string.attachment_unsupported), style = MaterialTheme.typography.bodySmall)
            }
            if (!file.cloudLink) {
                IconButton(onClick = onSave, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                    Icon(Icons.DownloadW500Rounded, stringResource(Res.string.attachment_save_file, file.name))
                }
                IconButton(onClick = onShare, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                    Icon(Icons.ShareW500Rounded, stringResource(Res.string.attachment_share_file, file.name))
                }
            }
        }
    }
}
