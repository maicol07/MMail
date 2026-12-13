package it.maicol07.mmail.ui.components

import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import it.maicol07.mmail.data.*
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal fun gravatarUrl(address: String): HttpUrl {
    val hash = MessageDigest.getInstance("SHA-256").digest(address.trim().lowercase().toByteArray())
        .joinToString("") { "%02x".format(it) }
    return "https://www.gravatar.com/avatar/$hash".toHttpUrl().newBuilder()
        .addQueryParameter("s", "128").addQueryParameter("d", "404").build()
}

internal fun faviconUrl(address: String): HttpUrl? {
    val domain = address.substringAfter('@', "").lowercase()
    if (domain in setOf("gmail.com", "outlook.com", "hotmail.com", "yahoo.com", "live.com", "icloud.com", "aol.com", "proton.me", "protonmail.com")) return null
    if (!domain.matches(Regex("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,}"))) return null
    return "https://www.google.com/s2/favicons".toHttpUrl().newBuilder()
        .addQueryParameter("domain", domain).addQueryParameter("sz", "128").build()
}

private data class AvatarKey(val address: String, val owner: Boolean, val options: RenderingOptions)

private class ProviderAvatarLoader(private val provider: AccountMailProvider?) : AvatarLoader {
    private val cache = LinkedHashMap<AvatarKey, ImageBitmap?>()
    private val requests = Semaphore(4)
    private val client = mailHttpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()

    override suspend fun load(address: String, owner: Boolean, options: RenderingOptions): ImageBitmap? {
        if (provider == null || (!owner && (!options.senderPictures || !isValidRecipient(address)))) return null
        val key = AvatarKey(address.trim().lowercase(), owner, options)
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        return requests.withPermit {
            synchronized(cache) { if (cache.containsKey(key)) return@withPermit cache[key] }
            var image: ImageBitmap? = null
            // Transient failures are not cached, so a later composition (e.g. re-enabling a source) retries them.
            var transient = false
            if (owner || options.directoryPictures) {
                try {
                    val bytes = provider.photo(if (owner || address.equals(provider.activeAccount?.address, ignoreCase = true)) null else address)
                    image = withContext(Dispatchers.IO) { bytes?.let { decode(it) } }
                } catch (exception: MailProviderException) {
                    Log.d("MMail", "operation=avatar source=directory failure=${exception.failure}")
                    transient = exception.failure == MailFailure.Network || exception.failure == MailFailure.Throttled
                }
            }
            try {
                if (!owner && image == null && options.gravatar) image = download(gravatarUrl(address))
                if (!owner && image == null && options.favicons) image = faviconUrl(address)?.let { download(it) }
            } catch (exception: IOException) {
                Log.d("MMail", "operation=avatar source=external failure=Network")
                transient = true
            }
            if (image == null && transient) return@withPermit null
            synchronized(cache) {
                if (cache.size >= 128) cache.remove(cache.keys.first())
                cache[key] = image
            }
            image
        }
    }

    /** Returns null when the source has no usable picture; throws [IOException] for transient failures. */
    private suspend fun download(url: HttpUrl): ImageBitmap? = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.isRedirect && url.host == "www.google.com") {
                val target = response.header("Location")?.let { url.resolve(it) }
                if (target?.scheme == "https" && target.host.matches(Regex("t[0-3]\\.gstatic\\.com")) && target.encodedPath == "/faviconV2") {
                    return@use download(target)
                }
            }
            if (response.code == 429 || response.code >= 500) throw IOException("HTTP ${response.code}")
            if (!response.isSuccessful) return@use null
            val source = response.body?.source() ?: return@use null
            source.request(2_097_153L)
            if (source.buffer.size > 2_097_152L) return@use null
            decode(source.readByteArray())
        }
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048) return null
        // Avatars render at most ~48 dp; decoding near 128 px bounds memory for the cache and the pixel scan.
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 128) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        // Transparent placeholders must keep the initials visible.
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return if (pixels.any { (it ushr 24) != 0 }) bitmap.asImageBitmap() else null
    }
}

@Composable
actual fun rememberAvatarLoader(provider: MailProvider, accountId: String?): AvatarLoader =
    remember(provider, accountId) { ProviderAvatarLoader(provider as? AccountMailProvider) }
