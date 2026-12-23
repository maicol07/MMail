package it.maicol07.mmail.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import it.maicol07.mmail.data.MailProvider
import it.maicol07.mmail.data.RenderingOptions

interface AvatarLoader {
    suspend fun load(address: String, owner: Boolean, options: RenderingOptions): ImageBitmap?
}

val LocalAvatarLoader = staticCompositionLocalOf<AvatarLoader?> { null }
/** The loaders of every account by ID, while their messages are shown together. */
val LocalAccountAvatarLoaders = staticCompositionLocalOf<Map<String, AvatarLoader>> { emptyMap() }
val LocalAvatarOptions = staticCompositionLocalOf { RenderingOptions() }

/** Loads the pictures in [content] as [accountId], which may not be the selected account. */
@Composable
fun WithAccountAvatars(accountId: String?, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalAvatarLoader provides (LocalAccountAvatarLoaders.current[accountId] ?: LocalAvatarLoader.current), content = content)

@Composable
expect fun rememberAvatarLoader(provider: MailProvider, accountId: String?): AvatarLoader
