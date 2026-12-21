package it.maicol07.mmail

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import it.maicol07.mmail.data.MailAttachment
import it.maicol07.mmail.data.OutgoingAttachment
import it.maicol07.mmail.data.attachmentMimeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Virtual documents have no byte stream to attach. */
private class OpenDocuments : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
}

@Composable
actual fun rememberAttachmentPicker(onPicked: (List<OutgoingAttachment>) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val picked by rememberUpdatedState(onPicked)
    val contract = remember { OpenDocuments() }
    val launcher = rememberLauncherForActivityResult(contract) { uris ->
        if (uris.isNotEmpty()) scope.launch { picked(withContext(Dispatchers.IO) { uris.map { describe(resolver, it) } }) }
    }
    return { launcher.launch(arrayOf("*/*")) }
}

/** Name, type and size come from another app: control characters are dropped and a missing size stays unknown. */
private fun describe(resolver: ContentResolver, uri: Uri): OutgoingAttachment {
    var name: String? = null
    var size: Long? = null
    var type: String? = null
    try {
        type = resolver.getType(uri)
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
                size = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)?.takeIf { it >= 0 }
            }
        }
    } catch (_: SecurityException) {
        // Still listed; sending reports that the document cannot be read.
    }
    val safeName = name.orEmpty().substringAfterLast('/').filterNot { it.isISOControl() }.ifBlank { "attachment" }
    return OutgoingAttachment(uri.toString(), safeName, attachmentMimeType(MailAttachment("", safeName, type.orEmpty())), size)
}
