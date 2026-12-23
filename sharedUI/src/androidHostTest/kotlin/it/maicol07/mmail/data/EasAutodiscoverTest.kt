package it.maicol07.mmail.data

import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class EasAutodiscoverTest {
    private val credentials = EasCredentials("", "DOMAIN\\user", "test-password", "user@example.com")
    private val requests = mutableListOf<Request>()

    /** Answers by host; unknown hosts are unreachable. */
    private fun autodiscover(vararg hosts: Pair<String, (Request) -> Response>) = EasAutodiscover(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request().also(requests::add)
        (hosts.toMap()[request.url.host] ?: throw IOException("unreachable"))(request)
    }.build())

    private fun reply(request: Request, code: Int, body: String = "", vararg headers: Pair<String, String>): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody())
            .apply { headers.forEach { (name, value) -> header(name, value) } }.build()

    private fun authenticated(answer: (Request) -> Response): (Request) -> Response = { request ->
        if (request.header("Authorization") == null) reply(request, 401, "", "WWW-Authenticate" to "Basic realm=\"mail\"") else answer(request)
    }

    private fun action(content: String) = """<?xml version="1.0" encoding="utf-8"?>
        <Autodiscover xmlns="http://schemas.microsoft.com/exchange/autodiscover/responseschema/2006">
        <Response xmlns="http://schemas.microsoft.com/exchange/autodiscover/mobilesync/responseschema/2006"><Action>$content</Action></Response></Autodiscover>"""

    private fun settings(url: String) = action("<Settings><Server><Type>CertEnroll</Type><Url>https://cert.example.com</Url></Server>" +
        "<Server><Type>MobileSync</Type><Url>$url</Url><Name>$url</Name></Server></Settings>")

    private val endpoint = "https://mail.example.com/Microsoft-Server-ActiveSync"

    @Test fun findsTheEndpointAndSendsCredentialsOnlyAfterAChallenge() = runBlocking {
        val client = autodiscover("autodiscover.example.com" to authenticated { reply(it, 200, settings(endpoint)) })
        assertEquals(EasDiscovery.Found(endpoint), client.discover(credentials, null))
        assertEquals(listOf(false, true), requests.map { it.header("Authorization") != null })
        assertTrue(requests.all { it.isHttps && it.method == "POST" })
    }

    @Test fun fallsBackToTheDomainAndIgnoresWebPages() = runBlocking {
        val client = autodiscover("autodiscover.example.com" to { reply(it, 200, "<html><body>Parked</body></html>") },
            "example.com" to authenticated { reply(it, 200, settings(endpoint)) })
        assertEquals(EasDiscovery.Found(endpoint), client.discover(credentials, null))
        assertNull(requests.first().header("Authorization"))
    }

    @Test fun asksBeforeContactingAnotherHostAndContinuesWhenConfirmed() = runBlocking {
        val client = autodiscover(
            "autodiscover.example.com" to authenticated { request ->
                if (request.url.encodedPath == "/moved") reply(request, 302, "", "Location" to "https://hosting.example.net/autodiscover.xml")
                else reply(request, 302, "", "Location" to "/moved")
            },
            "hosting.example.net" to authenticated { reply(it, 200, settings(endpoint)) },
        )
        val redirect = client.discover(credentials, null)
        assertEquals(EasDiscovery.Redirect("https://hosting.example.net/autodiscover.xml", "hosting.example.net", "user@example.com"), redirect)
        assertTrue(requests.none { it.url.host == "hosting.example.net" })
        assertEquals(EasDiscovery.Found(endpoint), client.discover(credentials, redirect as EasDiscovery.Redirect))
    }

    @Test fun asksBeforeFollowingAnAddressRedirect() = runBlocking {
        val client = autodiscover("autodiscover.example.com" to { reply(it, 200, action("<Redirect>user@example.net</Redirect>")) })
        assertEquals(EasDiscovery.Redirect("https://autodiscover.example.net/autodiscover/autodiscover.xml", "autodiscover.example.net", "user@example.net"),
            client.discover(credentials, null))
    }

    @Test fun rejectsInsecureTargetsLoopsAndWrongPasswords() = runBlocking {
        suspend fun failure(answer: (Request) -> Response) =
            assertFailsWith<MailProviderException> { autodiscover("autodiscover.example.com" to answer).discover(credentials, null) }.failure
        assertEquals(MailFailure.ServerNotFound, failure { reply(it, 302, "", "Location" to "http://autodiscover.example.com/plain") })
        assertEquals(MailFailure.ServerNotFound, failure { reply(it, 302, "", "Location" to "/again") })
        assertEquals(MailFailure.ServerNotFound, failure { reply(it, 200, settings("http://mail.example.com/Microsoft-Server-ActiveSync")) })
        assertTrue(requests.all { it.isHttps })
        assertEquals(MailFailure.Authentication, failure { reply(it, 401, "", "WWW-Authenticate" to "Basic realm=\"mail\"") })
    }
}
