package it.maicol07.mmail.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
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
    fun loadedImageHidesContainerBackground() {
        val transparentWithPixel = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.RED)
        }.asImageBitmap()
        val loader = object : AvatarLoader {
            override suspend fun load(address: String, owner: Boolean, options: RenderingOptions): ImageBitmap =
                transparentWithPixel
        }
        compose.setContent {
            CompositionLocalProvider(LocalAvatarLoader provides loader) {
                Box(Modifier.background(ComposeColor.White).testTag("avatar-host")) {
                    SenderAvatar("Alice", 0, address = "logo@example.com")
                }
            }
        }
        compose.waitForIdle()
        val captured = compose.onNodeWithTag("avatar-host").captureToImage().asAndroidBitmap()
        assertEquals(Color.WHITE, captured.getPixel(captured.width / 2, captured.height / 2))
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
