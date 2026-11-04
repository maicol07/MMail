package it.maicol07.mmail.ui

import android.graphics.Color
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import it.maicol07.mmail.data.RenderingOptions
import it.maicol07.mmail.ui.components.AvatarLoader
import it.maicol07.mmail.ui.components.rememberAvatarLoader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AvatarLoaderTest {
    @get:Rule val compose = createComposeRule()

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
