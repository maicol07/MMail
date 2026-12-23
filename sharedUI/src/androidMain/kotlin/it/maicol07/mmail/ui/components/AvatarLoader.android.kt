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

private val personalMailDomains = setOf(
    "gmail.com", "outlook.com", "hotmail.com", "yahoo.com", "live.com", "icloud.com", "aol.com", "proton.me", "protonmail.com",
)
private val multiPartPublicSuffixes = setOf(
    "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
    "com.au", "net.au", "org.au", "edu.au", "gov.au",
    "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
    "co.nz", "net.nz", "org.nz", "co.za", "co.in", "co.kr", "co.il", "co.id", "co.th",
    "com.br", "com.mx", "com.ar", "com.tr", "com.cn", "com.hk", "com.tw", "com.sg", "com.my", "com.pl", "com.es", "com.pt",
    "gov.it", "edu.it", "github.io",
)
private val domainPattern = Regex("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,}")

private fun registrableDomain(domain: String): String? {
    try {
        return HttpUrl.Builder().scheme("https").host(domain).build().topPrivateDomain()
    } catch (_: IllegalStateException) {
        // OkHttp's Android public suffix list requires AndroidX Startup, which is absent in JVM host tests.
    }
    val labels = domain.split('.')
    if (labels.size < 2) return null
    val tail = "${labels[labels.size - 2]}.${labels.last()}"
    if (tail in multiPartPublicSuffixes) {
        return if (labels.size >= 3) labels.takeLast(3).joinToString(".") else null
    }
    return tail
}

internal fun faviconUrls(address: String): List<HttpUrl> {
    val domain = address.trim().substringAfter('@', "").lowercase()
    if (!domain.matches(domainPattern) || ".." in domain) return emptyList()
    val registrable = registrableDomain(domain) ?: return emptyList()
    if (domain in personalMailDomains || registrable in personalMailDomains) return emptyList()
    // Many transactional/newsletter senders use mail subdomains (e.g. email.apple.com) that have no favicon of their own.
    return listOfNotNull(domain, registrable.takeIf { it != domain }).map { candidate ->
        "https://www.google.com/s2/favicons".toHttpUrl().newBuilder()
            .addQueryParameter("domain", candidate).addQueryParameter("sz", "128").build()
    }
}

private data class AvatarKey(val address: String, val owner: Boolean, val options: RenderingOptions)

internal class ProviderAvatarLoader(private val provider: AccountMailProvider?, private val accountId: String?) : AvatarLoader {
    private val cache = LinkedHashMap<AvatarKey, ImageBitmap?>()
    private val requests = Semaphore(4)
    private val client = mailHttpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()

    override suspend fun load(address: String, owner: Boolean, options: RenderingOptions): ImageBitmap? {
        val senderSources = options.senderPictures && isValidRecipient(address)
        if (provider == null || (!owner && !senderSources)) return null
        val key = AvatarKey(address.trim().lowercase(), owner, options)
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        return requests.withPermit {
            synchronized(cache) { if (cache.containsKey(key)) return@withPermit cache[key] }
            var image: ImageBitmap? = null
            // Transient failures are not cached, so a later composition (e.g. re-enabling a source) retries them.
            var transient = false
            if (owner || options.directoryPictures) {
                try {
                    val account = accountId ?: provider.activeAccount?.id ?: throw MailProviderException(MailFailure.Authentication)
                    val own = owner || address.equals(provider.accounts.find { it.id == account }?.address, ignoreCase = true)
                    val bytes = provider.photoOf(account, if (own) null else address)
                    image = withContext(Dispatchers.IO) { bytes?.let { decode(it) } }
                } catch (exception: MailProviderException) {
                    Log.d("MMail", "operation=avatar source=directory failure=${exception.failure}")
                    transient = exception.failure == MailFailure.Network || exception.failure == MailFailure.Throttled
                }
            }
            if (senderSources && image == null && options.gravatar) {
                try {
                    image = download(gravatarUrl(address))
                } catch (exception: IOException) {
                    Log.d("MMail", "operation=avatar source=gravatar failure=Network")
                    transient = true
                }
            }
            if (senderSources && image == null && options.favicons) {
                for (url in faviconUrls(address)) {
                    try {
                        image = download(url)
                        if (image != null) break
                    } catch (exception: IOException) {
                        Log.d("MMail", "operation=avatar source=favicon failure=Network")
                        transient = true
                    }
                }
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
        val redirect = client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.isRedirect && url.host == "www.google.com") {
                val target = response.header("Location")?.let { url.resolve(it) }
                if (target?.scheme == "https" && target.host.matches(Regex("t\\d+\\.gstatic\\.com")) && target.encodedPath == "/faviconV2") {
                    return@use target
                }
            }
            if (response.code == 429 || response.code >= 500) throw IOException("HTTP ${response.code}")
            if (!response.isSuccessful) return@withContext null
            val source = response.body.source()
            source.request(2_097_153L)
            if (source.buffer.size > 2_097_152L) return@withContext null
            return@withContext decode(source.readByteArray())
        }
        download(redirect)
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
    remember(provider, accountId) { ProviderAvatarLoader(provider as? AccountMailProvider, accountId) }
