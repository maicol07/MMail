package it.maicol07.mmail.data

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

internal fun loadRenderingPreferences(context: Context): RenderingPreferences {
    val storage = context.getSharedPreferences("message_rendering", Context.MODE_PRIVATE)
    fun swipe(key: String, default: SwipeAction) = SwipeAction.entries.find { it.name == storage.getString(key, null) } ?: default
    return RenderingPreferences(
        RenderingOptions(
            images = storage.getBoolean("images", false),
            javaScript = storage.getBoolean("javascript", false),
            externalStyles = storage.getBoolean("external_styles", false),
            senderPictures = storage.getBoolean("sender_pictures", true),
            directoryPictures = storage.getBoolean("directory_pictures", true),
            gravatar = storage.getBoolean("gravatar", true),
            favicons = storage.getBoolean("favicons", true),
            swipeLeft = swipe("swipe_left", SwipeAction.Archive),
            swipeRight = swipe("swipe_right", SwipeAction.None),
            htmlComposer = storage.getBoolean("html_composer", true),
            conversations = storage.getBoolean("conversations", true),
        ),
        save = { value ->
            storage.edit().putBoolean("images", value.images).putBoolean("javascript", value.javaScript)
                .putBoolean("external_styles", value.externalStyles)
                .putBoolean("sender_pictures", value.senderPictures).putBoolean("directory_pictures", value.directoryPictures)
                .putBoolean("gravatar", value.gravatar).putBoolean("favicons", value.favicons)
                .putString("swipe_left", value.swipeLeft.name).putString("swipe_right", value.swipeRight.name)
                .putBoolean("html_composer", value.htmlComposer)
                .putBoolean("conversations", value.conversations).apply()
        },
    )
}

@Composable
actual fun rememberRenderingPreferences(): RenderingPreferences {
    val context = LocalContext.current.applicationContext
    return remember(context) { loadRenderingPreferences(context) }
}
