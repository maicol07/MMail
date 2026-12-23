package it.maicol07.mmail.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class RenderingOptions(
    val images: Boolean = false,
    val javaScript: Boolean = false,
    val externalStyles: Boolean = false,
    val senderPictures: Boolean = true,
    val directoryPictures: Boolean = true,
    val gravatar: Boolean = true,
    val favicons: Boolean = true,
    val swipeLeft: SwipeAction = SwipeAction.Archive,
    val swipeRight: SwipeAction = SwipeAction.None,
    /** Format of new messages; existing drafts keep theirs. */
    val htmlComposer: Boolean = true,
    /** Lists one row per conversation instead of one per message. */
    val conversations: Boolean = true,
)

class RenderingPreferences(initial: RenderingOptions, private val save: (RenderingOptions) -> Unit) {
    var options: RenderingOptions by mutableStateOf(initial)
        private set

    fun update(value: RenderingOptions) {
        save(value)
        options = value
    }
}

@Composable
expect fun rememberRenderingPreferences(): RenderingPreferences
