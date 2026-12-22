package it.maicol07.mmail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import it.maicol07.mmail.data.InlineImage
import it.maicol07.mmail.data.RenderingOptions

@Composable
expect fun HtmlMessageBody(
    html: String, modifier: Modifier, options: RenderingOptions = RenderingOptions(),
    /** Called only while images are enabled. */
    loadInlineImage: suspend (contentId: String) -> InlineImage? = { null }, onReady: () -> Unit = {},
)
