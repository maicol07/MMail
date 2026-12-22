package it.maicol07.mmail.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** Searches Google contacts; saved and "other" contacts need different scopes from the Workspace directory. */
internal class PeopleClient(
    private val token: String,
    private val baseUrl: HttpUrl = "https://people.googleapis.com/v1/".toHttpUrl(),
) {
    /** Saved contacts and the "other contacts" collected from past mail. Google asks for a search with an empty [query] first, which refreshes its cache. */
    suspend fun search(query: String): List<Contact> = coroutineScope {
        listOf("people:searchContacts", "otherContacts:search").map { method -> async { search(method, query) } }.awaitAll().flatten()
    }

    /** Colleagues and shared contacts of the account's Google Workspace domain. */
    suspend fun searchDirectory(query: String): List<Contact> =
        search("people:searchDirectoryPeople", query, listOf("DIRECTORY_SOURCE_TYPE_DOMAIN_PROFILE", "DIRECTORY_SOURCE_TYPE_DOMAIN_CONTACT"))

    private suspend fun search(method: String, query: String, sources: List<String> = emptyList()): List<Contact> {
        val url = baseUrl.newBuilder().addPathSegment(method).addQueryParameter("query", query)
            .addQueryParameter("readMask", "names,emailAddresses").addQueryParameter("pageSize", "10")
            .apply { sources.forEach { addQueryParameter("sources", it) } }.build()
        val bytes = MailHttp.execute(Request.Builder().url(url).header("Authorization", "Bearer $token").build())
        try {
            val response = JSONObject(bytes.toString(Charsets.UTF_8))
            val results = response.optJSONArray("results") ?: response.optJSONArray("people") ?: return emptyList()
            return (0 until results.length()).flatMap { index ->
                val person = results.getJSONObject(index).let { if (response.has("results")) it.getJSONObject("person") else it }
                val name = person.optJSONArray("names")?.optJSONObject(0)?.optString("displayName").orEmpty()
                val addresses = person.optJSONArray("emailAddresses")
                (0 until (addresses?.length() ?: 0)).map { Contact(name, addresses!!.getJSONObject(it).optString("value").trim()) }
            }.filter { isValidRecipient(it.address) }
        } catch (exception: JSONException) {
            throw MailProviderException(MailFailure.InvalidResponse, exception)
        }
    }
}
