package it.maicol07.mmail.ui.components

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun attachmentSizeLabel(size: Long): String = Formatter.formatFileSize(LocalContext.current, size)
