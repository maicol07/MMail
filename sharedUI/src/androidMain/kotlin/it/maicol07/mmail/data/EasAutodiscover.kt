package it.maicol07.mmail.data

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.parser.Parser

/**
 * Finds the ActiveSync endpoint of an address through POX Autodiscover (`mobilesync` schema).
 * Credentials are sent over HTTPS only, after a Basic challenge, and never to a redirect's host without confirmation.
 * ponytail: skips the DNS SRV lookup and the plain HTTP redirect probe; add SRV if a real server needs it.
 */
internal class EasAutodiscover(private val transport: OkHttpClient = mailHttpClient) {
    suspend fun discover(credentials: EasCredentials, confirmed: EasDiscovery.Redirect?): EasDiscovery {
        val starts = if (confirmed != null) listOf(confirmed.url.toHttpUrlOrNull()?.takeIf { it.isHttps })
            // The dedicated host goes first, so the domain's website only sees credentials when there is none.
            else credentials.address.substringAfterLast('@').let { listOf(autodiscoverUrl("autodiscover.$it"), autodiscoverUrl(it)) }
        return starts.filterNotNull().firstNotNullOfOrNull { query(it, confirmed?.address ?: credentials.address, credentials) }
            ?: throw MailProviderException(MailFailure.ServerNotFound)
    }

    /** Null when [start] offers no usable answer, so the next candidate can be tried. */
    private suspend fun query(start: HttpUrl, startAddress: String, credentials: EasCredentials): EasDiscovery? {
        val authorization = Credentials.basic(credentials.username, credentials.password, Charsets.UTF_8)
        var url = start
        var address = startAddress
        repeat(MAX_HOPS) {
            val reply = try {
                post(url, address, null).let { if (it.basicChallenge) post(url, address, authorization) else it }
            } catch (_: IOException) {
                return null
            }
            if (reply.basicChallenge) throw MailProviderException(MailFailure.Authentication)
            val target = when (reply.code) {
                200 -> {
                    val action = Jsoup.parse(reply.body, "", Parser.xmlParser()).selectFirst("Response > Action") ?: return null
                    val server = action.select("Settings > Server").find { it.selectFirst("> Type")?.text() == "MobileSync" }
                    if (server != null) return found(server.selectFirst("> Url")?.text().orEmpty())
                    address = action.selectFirst("> Redirect")?.text()?.takeIf(::isValidRecipient) ?: return null
                    autodiscoverUrl("autodiscover." + address.substringAfterLast('@'))
                }
                in 300..399 -> reply.location?.let(url::resolve)
                else -> null
            }
            if (target == null || !target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) return null
            if (target.host != url.host) return EasDiscovery.Redirect(target.toString(), target.host, address)
            url = target
        }
        return null
    }

    private fun found(server: String): EasDiscovery? = try {
        EasDiscovery.Found(easEndpoint(server).toString())
    } catch (_: MailProviderException) {
        null
    }

    private class Reply(val code: Int, val basicChallenge: Boolean, val location: String?, val body: String)

    private suspend fun post(url: HttpUrl, address: String, authorization: String?): Reply = withContext(Dispatchers.IO) {
        val escaped = Entities.escape(address, Document.OutputSettings().escapeMode(Entities.EscapeMode.xhtml))
        val body = """<?xml version="1.0" encoding="utf-8"?><Autodiscover xmlns="$SCHEMA/requestschema/2006"><Request>""" +
            "<EMailAddress>$escaped</EMailAddress><AcceptableResponseSchema>$SCHEMA/responseschema/2006</AcceptableResponseSchema></Request></Autodiscover>"
        val request = Request.Builder().url(url).header("User-Agent", "MMail/0.1").post(body.toRequestBody("text/xml; charset=utf-8".toMediaType()))
        if (authorization != null) request.header("Authorization", authorization)
        transport.newCall(request.build()).execute().use { response ->
            Reply(response.code, response.code == 401 && response.challenges().any { it.scheme.equals("Basic", ignoreCase = true) },
                response.header("Location"), response.peekBody(MAX_RESPONSE).string())
        }
    }

    private fun autodiscoverUrl(host: String): HttpUrl? = try {
        HttpUrl.Builder().scheme("https").host(host).addPathSegments("autodiscover/autodiscover.xml").build()
    } catch (_: IllegalArgumentException) {
        // The address accepts characters that a host name does not.
        null
    }

    private companion object {
        const val SCHEMA = "http://schemas.microsoft.com/exchange/autodiscover/mobilesync"
        const val MAX_HOPS = 5
        const val MAX_RESPONSE = 256L * 1024
    }
}
