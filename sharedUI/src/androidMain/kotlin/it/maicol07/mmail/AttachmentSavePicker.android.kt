package it.maicol07.mmail

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import it.maicol07.mmail.data.MailAttachment
import it.maicol07.mmail.data.attachmentFileName
import it.maicol07.mmail.data.attachmentMimeType

@Composable
actual fun rememberAttachmentSavePicker(onResult: (String?) -> Unit): (MailAttachment) -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        onResult(if (result.resultCode == Activity.RESULT_OK) result.data?.data?.toString() else null)
    }
    return { file ->
        launcher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(attachmentMimeType(file)).putExtra(Intent.EXTRA_TITLE, attachmentFileName(file.name)))
    }
}
