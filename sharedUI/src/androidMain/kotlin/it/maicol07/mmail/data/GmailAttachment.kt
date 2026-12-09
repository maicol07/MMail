package it.maicol07.mmail.data

import com.fasterxml.jackson.core.Base64Variant
import com.fasterxml.jackson.core.JacksonException
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.filter.FilteringParserDelegate
import com.fasterxml.jackson.core.filter.JsonPointerBasedFilter
import com.fasterxml.jackson.core.filter.TokenFilter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import org.json.JSONObject

private val gmailJson = JsonFactory.builder().streamReadConstraints(StreamReadConstraints.builder()
    .maxNestingDepth(256).maxStringLength(16 * 1024 * 1024).build()).build()
private val gmailBase64 = Base64Variant("Gmail", "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_", true, '=', Int.MAX_VALUE).withPaddingAllowed()

internal fun streamGmailAttachment(input: InputStream, pointer: String, destination: File) {
    try {
        gmailJson.createParser(input).use { parser ->
            val filtered = FilteringParserDelegate(parser, JsonPointerBasedFilter(pointer), false, false)
            if (filtered.nextToken() != JsonToken.VALUE_STRING) throw MailProviderException(MailFailure.InvalidResponse)
            destination.outputStream().use { parser.readBinaryValue(gmailBase64, it) }
            while (parser.nextToken() != null) parser.skipChildren()
        }
    } catch (exception: JacksonException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
    catch (exception: IllegalArgumentException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
}

private class MessageBodyFilter(private val path: String, private val excluded: Set<String>) : TokenFilter() {
    private fun at(path: String): TokenFilter? = when {
        path in excluded -> null
        excluded.any { it.startsWith("$path/") } -> MessageBodyFilter(path, excluded)
        else -> INCLUDE_ALL
    }
    override fun includeProperty(name: String): TokenFilter? = at("$path/${name.replace("~", "~0").replace("/", "~1")}")
    override fun includeElement(index: Int): TokenFilter? = at("$path/$index")
    override fun includeEmptyObject(contentsFiltered: Boolean): Boolean = true
    override fun includeEmptyArray(contentsFiltered: Boolean): Boolean = true
}

internal fun readGmailMessage(input: InputStream, excluded: Set<String>): JSONObject {
    try {
        val output = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (size().toLong() + length > 16 * 1024 * 1024) throw MailProviderException(MailFailure.InvalidResponse)
                super.write(bytes, offset, length)
            }
        }
        gmailJson.createParser(input).use { parser ->
            val filtered = FilteringParserDelegate(parser, MessageBodyFilter("", excluded), true, true)
            if (filtered.nextToken() != JsonToken.START_OBJECT) throw MailProviderException(MailFailure.InvalidResponse)
            gmailJson.createGenerator(output).use { it.copyCurrentStructure(filtered) }
            if (filtered.nextToken() != null) throw MailProviderException(MailFailure.InvalidResponse)
        }
        return JSONObject(output.toString(Charsets.UTF_8.name()))
    } catch (exception: JacksonException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
}
