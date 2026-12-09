package it.maicol07.mmail

import androidx.compose.runtime.Composable
import it.maicol07.mmail.data.MailAttachment

@Composable
expect fun rememberAttachmentSavePicker(onResult: (String?) -> Unit): (MailAttachment) -> Unit
