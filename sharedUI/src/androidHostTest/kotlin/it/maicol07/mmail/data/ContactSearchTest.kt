package it.maicol07.mmail.data

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer

class ContactSearchTest {
    @Test fun graphQuotesTheQueryAndSkipsPeopleWithoutAnAddress() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"value":[
                {"displayName":"Mario Rossi","scoredEmailAddresses":[{"address":"mario@example.com"},{"address":"/o=Exchange/cn=mario"}]},
                {"displayName":null,"scoredEmailAddresses":[{"address":"info@example.com"}]},{"displayName":"No address"}]}"""))
            assertEquals(listOf(Contact("Mario Rossi", "mario@example.com"), Contact("", "info@example.com")),
                GraphClient({ "token" }, server.url("/v1.0/")).searchContacts("ma\"rio"))
            val url = server.takeRequest().requestUrl!!
            assertEquals("/v1.0/me/people", url.encodedPath)
            assertEquals("\"ma rio\"", url.queryParameter("\$search"))
        }
    }

    @Test fun googleMergesSavedAndOtherContacts() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                    "/v1/people:searchContacts" -> MockResponse().setBody(
                        """{"results":[{"person":{"names":[{"displayName":"Mario Rossi"}],"emailAddresses":[{"value":"mario@example.com"}]}},{"person":{}}]}""")
                    "/v1/otherContacts:search" -> MockResponse().setBody("""{"results":[{"person":{"emailAddresses":[{"value":"marta@example.com"}]}}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            assertEquals(listOf(Contact("Mario Rossi", "mario@example.com"), Contact("", "marta@example.com")),
                PeopleClient("token", server.url("/v1/")).search("mar"))
            val request = server.takeRequest()
            assertEquals("Bearer token", request.getHeader("Authorization"))
            assertEquals("mar", request.requestUrl!!.queryParameter("query"))
        }
    }

    @Test fun googleSearchesTheWorkspaceDirectory() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(
                """{"people":[{"names":[{"displayName":"Mario Rossi"}],"emailAddresses":[{"value":"mario@example.com"}]},{}],"totalSize":2}"""))
            assertEquals(listOf(Contact("Mario Rossi", "mario@example.com")), PeopleClient("token", server.url("/v1/")).searchDirectory("mar"))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/v1/people:searchDirectoryPeople", request.requestUrl!!.encodedPath)
            assertEquals(listOf("DIRECTORY_SOURCE_TYPE_DOMAIN_PROFILE", "DIRECTORY_SOURCE_TYPE_DOMAIN_CONTACT"), request.requestUrl!!.queryParameterValues("sources"))
        }
    }

    @Test fun easSearchesTheGlobalAddressList() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            fun answer(status: String) = MockResponse().setBody(Buffer().write(EasWbxml.encode(eas("15:Search", eas("15:Status", "1"),
                eas("15:Response", eas("15:Store", eas("15:Status", status),
                    eas("15:Result", eas("15:Properties", eas("16:DisplayName", "Mario Rossi"), eas("16:EmailAddress", "mario@example.com"))),
                    eas("15:Result")))))))
            val client = EasClient(EasCredentials("https://exchange.example.com", "user", "test-password", "user@example.com"), "device", server.url("/eas"))
            server.enqueue(answer("1"))
            assertEquals(listOf(Contact("Mario Rossi", "mario@example.com")), client.searchContacts("mario"))
            val store = EasWbxml.decode(server.takeRequest().body.readByteArray()).child("15:Store")!!
            assertEquals("GAL" to "mario", store.value("15:Name") to store.value("15:Query"))
            server.enqueue(answer("3"))
            assertEquals(MailFailure.Rejected, assertFailsWith<MailProviderException> { client.searchContacts("mario") }.failure)
        }
    }
}
