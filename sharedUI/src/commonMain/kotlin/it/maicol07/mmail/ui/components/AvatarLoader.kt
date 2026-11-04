package it.maicol07.mmail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import it.maicol07.mmail.data.MailProvider
import it.maicol07.mmail.data.RenderingOptions

interface AvatarLoader {
    suspend fun load(address: String, owner: Boolean, options: RenderingOptions): ImageBitmap?
}

val LocalAvatarLoader = staticCompositionLocalOf<AvatarLoader?> { null }
val LocalAvatarOptions = staticCompositionLocalOf { RenderingOptions() }

@Composable
expect fun rememberAvatarLoader(provider: MailProvider, accountId: String?): AvatarLoader
