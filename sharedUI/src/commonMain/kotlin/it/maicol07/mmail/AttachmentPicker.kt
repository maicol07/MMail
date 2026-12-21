package it.maicol07.mmail

import androidx.compose.runtime.Composable
import it.maicol07.mmail.data.OutgoingAttachment

/** Returns an action that opens the system document picker for one or more files. */
@Composable
expect fun rememberAttachmentPicker(onPicked: (List<OutgoingAttachment>) -> Unit): () -> Unit
