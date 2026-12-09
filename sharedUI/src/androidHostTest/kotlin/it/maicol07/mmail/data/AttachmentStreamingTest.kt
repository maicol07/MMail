package it.maicol07.mmail.data

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import kotlin.test.*

class AttachmentStreamingTest {
    private fun largeJson(): InputStream {
        val data = object : InputStream() {
            var remaining = 24 * 1024 * 1024
            override fun read(): Int = if (remaining-- > 0) 'A'.code else -1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                assertTrue(length <= 8192)
                if (remaining == 0) return -1
                val count = minOf(length, remaining)
                buffer.fill('A'.code.toByte(), offset, offset + count)
                remaining -= count
                return count
            }
        }
        return SequenceInputStream(Collections.enumeration(listOf(
            "{\"payload\":{\"parts\":[{\"mimeType\":\"application/pdf\",\"body\":{\"data\":\"".byteInputStream(),
            data,
            "\",\"size\":18874368}}]},\"id\":\"id\"}".byteInputStream(),
        )))
    }

    @Test fun streamsLargeBase64DirectlyToDiskWithBoundedReads() {
        val file = File.createTempFile("streaming-gmail", ".bin")
        try {
            largeJson().use { streamGmailAttachment(it, "/payload/parts/0/body/data", file) }
            assertEquals(18L * 1024 * 1024, file.length())
            file.inputStream().use { assertEquals(0, it.read()) }
        } finally { file.delete() }
    }

    @Test fun discardsAttachmentDataWhenReadingMessageBodiesRegardlessOfFieldOrder() {
        val message = largeJson().use { readGmailMessage(it, setOf("/payload/parts/0/body/data")) }
        assertEquals("id", message.getString("id"))
        val body = message.getJSONObject("payload").getJSONArray("parts").getJSONObject(0).getJSONObject("body")
        assertFalse(body.has("data"))
        assertEquals(18 * 1024 * 1024, body.getInt("size"))
    }

    @Test fun streamsLargeWbxmlAttachmentsAndRejectsTruncation() {
        val payload = ByteArray(18 * 1024 * 1024) { -128 }
        val encoded = EasWbxml.encode(eas("20:ItemOperations", eas("20:Properties", EasElement("20:Data", opaque = payload))))
        val input = object : ByteArrayInputStream(encoded) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                assertTrue(length <= 8192)
                return super.read(buffer, offset, length)
            }
        }
        val file = File.createTempFile("streaming-eas", ".bin")
        try {
            file.outputStream().use { EasWbxml.decodeAttachment(input, it) }
            assertEquals(payload.size.toLong(), file.length())
            file.inputStream().use { assertEquals(128, it.read()) }
            assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> {
                file.outputStream().use { EasWbxml.decodeAttachment(ByteArrayInputStream(encoded, 0, encoded.size - 4), it) }
            }.failure)
        } finally { file.delete() }
    }

    @Test fun rejectsMissingAndMalformedBase64Data() {
        val file = File.createTempFile("invalid-gmail", ".bin")
        try {
            for (json in listOf("{}", "{\"data\":\"!!!\"}", "{\"data\":\"AA\"")) {
                assertEquals(MailFailure.InvalidResponse, assertFailsWith<MailProviderException> {
                    streamGmailAttachment(json.byteInputStream(), "/data", file)
                }.failure)
            }
        } finally { file.delete() }
    }
}
