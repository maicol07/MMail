package it.maicol07.mmail.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

internal class MailHttpException(val statusCode: Int, val reason: String?, val projectNumber: String?) : Exception("HTTP $statusCode")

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

internal class MailHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()

    suspend fun execute(request: Request, sending: Boolean = false): ByteArray {
        var attempts = 0
        while (true) {
            try {
                return withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            val cause = httpException(response.code, response.peekBody(16_384).string())
                            val failure = when {
                                response.code == 403 && cause.reason in setOf("SERVICE_DISABLED", "accessNotConfigured") -> MailFailure.GoogleConfiguration
                                response.code == 401 -> MailFailure.Authentication
                                response.code == 429 -> MailFailure.Throttled
                                response.code == 449 -> MailFailure.DevicePolicy
                                sending && response.code >= 500 -> MailFailure.SendUncertain
                                else -> MailFailure.Rejected
                            }
                            throw MailProviderException(failure, cause)
                        }
                        val body = response.body ?: throw MailProviderException(MailFailure.InvalidResponse)
                        // Bound untrusted responses before parsing MIME or WBXML.
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        val input = body.byteStream()
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (output.size() + count > 16 * 1024 * 1024) throw MailProviderException(MailFailure.InvalidResponse)
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                }
            } catch (exception: IOException) {
                if (request.method == "GET" && attempts++ < 2) delay(250L * attempts)
                else throw MailProviderException(if (sending) MailFailure.SendUncertain else MailFailure.Network, exception)
            }
        }
    }
}
