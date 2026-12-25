package it.maicol07.mmail.data

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class MailHttpException(val statusCode: Int, val reason: String?, val projectNumber: String?) : Exception("HTTP $statusCode")

/** The HTTP status that caused this failure, if a server answered. */
internal val MailProviderException.httpStatus: Int? get() = (cause as? MailHttpException)?.statusCode

/** The array's elements, read one at a time; one that is not an object throws a [JSONException]. */
internal fun JSONArray.objects(): Sequence<JSONObject> = (0 until length()).asSequence().map(::getJSONObject)

private fun httpException(statusCode: Int, body: String): MailHttpException {
    val known = setOf("SERVICE_DISABLED", "accessNotConfigured", "insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT",
        "domainPolicy", "rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded", "forbidden")
    try {
        val error = JSONObject(body).optJSONObject("error")
        if (error != null) {
            for (field in listOf("details", "errors")) {
                val values = error.optJSONArray(field) ?: continue
                for (index in 0 until values.length()) {
                    val detail = values.optJSONObject(index) ?: continue
                    val reason = detail.optString("reason")
                    if (reason in known) {
                        val consumer = detail.optJSONObject("metadata")?.optString("consumer").orEmpty()
                        val project = Regex("projects/([0-9]{1,20})").matchEntire(consumer)?.groupValues?.get(1)
                        return MailHttpException(statusCode, reason, project)
                    }
                }
            }
        }
    } catch (_: JSONException) {
        // An HTML or truncated error response must retain its original HTTP failure.
    }
    return MailHttpException(statusCode, null, null)
}

/** One connection pool and dispatcher for every provider; variants share them through [OkHttpClient.newBuilder]. */
internal val mailHttpClient: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()

/** Attachment transfers may take longer than a normal call; stalled connections still time out. */
private val transferClient = mailHttpClient.newBuilder().callTimeout(0, TimeUnit.SECONDS).build()

/** Reads at most [limit] bytes so untrusted responses are bounded before parsing. */
internal fun InputStream.readLimited(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count == -1) break
        if (output.size() + count > limit) throw MailProviderException(MailFailure.InvalidResponse)
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal object MailHttp {
    suspend fun execute(request: Request, sending: Boolean = false): ByteArray =
        read(request, sending, mailHttpClient) { it.byteStream().readLimited(16 * 1024 * 1024) }

    /** Like [execute] for requests carrying attachments. */
    suspend fun upload(request: Request, sending: Boolean): ByteArray =
        read(request, sending, transferClient) { it.byteStream().readLimited(16 * 1024 * 1024) }

    suspend fun <T> stream(request: Request, consume: (InputStream) -> T): T = read(request, false, transferClient) { consume(it.byteStream()) }

    suspend fun <T> read(request: Request, sending: Boolean, transport: OkHttpClient = mailHttpClient, consume: (ResponseBody) -> T): T {
        var attempts = 0
        while (true) {
            try {
                return withContext(Dispatchers.IO) {
                    transport.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            val cause = httpException(response.code, response.peekBody(16_384).string())
                            val failure = when {
                                response.code == 403 && cause.reason in setOf("SERVICE_DISABLED", "accessNotConfigured") -> MailFailure.GoogleConfiguration
                                response.code == 401 -> MailFailure.Authentication
                                response.code == 413 -> MailFailure.AttachmentTooLarge
                                response.code == 429 || response.code == 403 && cause.reason in setOf("rateLimitExceeded", "userRateLimitExceeded") -> MailFailure.Throttled
                                response.code == 449 -> MailFailure.DevicePolicy
                                sending && (response.code >= 500 || response.code == 408) -> MailFailure.SendUncertain
                                else -> MailFailure.Rejected
                            }
                            throw MailProviderException(failure, cause)
                        }
                        consume(response.body ?: throw MailProviderException(MailFailure.InvalidResponse))
                    }
                }
            } catch (exception: IOException) {
                if (request.method == "GET" && attempts++ < 2) delay(250L * attempts)
                else throw MailProviderException(if (sending) MailFailure.SendUncertain else MailFailure.Network, exception)
            }
        }
    }
}
