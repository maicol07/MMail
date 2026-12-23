package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import it.maicol07.mmail.data.MailAttachment
import it.maicol07.mmail.data.MailFailure
import it.maicol07.mmail.ui.components.AttachmentFileChip
import it.maicol07.mmail.ui.components.ErrorCard
import it.maicol07.mmail.resources.*
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentSheet(files: List<MailAttachment>, busy: Boolean, downloadedBytes: (MailAttachment) -> Long?, failure: MailFailure?, onDismissFailure: () -> Unit, onOpen: (MailAttachment) -> Unit, onSave: (MailAttachment) -> Unit, onShare: (MailAttachment) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(Res.string.attachments), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(Res.string.attachment_open_notice), style = MaterialTheme.typography.bodyMedium)
            if (busy && files.none { downloadedBytes(it) != null }) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { ErrorCard(stringResource(it.title), onDismissFailure) }
            if (files.isEmpty()) Text(stringResource(Res.string.no_attachments))
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                items(files) { file ->
                    AttachmentFileChip(file, busy, downloadedBytes(file), { onOpen(file) }, { onSave(file) }, { onShare(file) })
                }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.close)) }
        }
    }
}
