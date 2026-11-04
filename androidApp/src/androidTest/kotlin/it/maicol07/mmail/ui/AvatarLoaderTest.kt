package it.maicol07.mmail.ui

import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import it.maicol07.mmail.data.RenderingOptions
import it.maicol07.mmail.ui.components.AvatarLoader
import it.maicol07.mmail.ui.components.LocalAvatarLoader
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.rememberAvatarLoader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AvatarLoaderTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun initialsOnlyAppearWhenThePhotoIsMissing() {
        val loader = object : AvatarLoader {
            override suspend fun load(address: String, owner: Boolean, options: RenderingOptions): ImageBitmap? =
                if (address == "photo@example.com") ImageBitmap(2, 2) else null
        }
        val address = mutableStateOf("missing@example.com")
        compose.setContent {
            CompositionLocalProvider(LocalAvatarLoader provides loader) {
                SenderAvatar("Alice", 0, address = address.value)
            }
        }
        compose.onNodeWithText("A").assertExists()
        compose.runOnIdle { address.value = "photo@example.com" }
        compose.waitForIdle()
        compose.onNodeWithText("A").assertDoesNotExist()
        compose.runOnIdle { address.value = "missing@example.com" }
        compose.onNodeWithText("A").assertExists()
    }

    @Test
    fun respectsPictureSettingsCachesPhotosAndSeparatesAccountCaches() {
        val provider = MultipleAccountsProvider()
        val account = mutableStateOf("a")
        lateinit var loader: AvatarLoader
        compose.setContent { loader = rememberAvatarLoader(provider, account.value) }
        val options = RenderingOptions(gravatar = false, favicons = false)
        runBlocking {
            assertNull(loader.load("sender@example.com", false, options.copy(senderPictures = false)))
            assertEquals(0, provider.photos)
            assertEquals(Color.RED, loader.load("a@example.com", true, options)!!.asAndroidBitmap().getPixel(0, 0))
            loader.load("a@example.com", true, options)
            assertEquals(1, provider.photos)
            provider.selectAccount("b")
        }
        compose.runOnIdle { account.value = "b" }
        compose.waitForIdle()
        runBlocking {
            assertEquals(Color.BLUE, loader.load("b@example.com", true, options)!!.asAndroidBitmap().getPixel(0, 0))
            assertEquals(2, provider.photos)
        }
    }
}
