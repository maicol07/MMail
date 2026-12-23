package it.maicol07.mmail.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.FilterInputStream
import java.io.PushbackInputStream
import org.kxml2.wap.WbxmlParser
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

internal data class EasElement(val tag: String, val text: String = "", val children: List<EasElement> = emptyList(), val opaque: ByteArray? = null, val opaqueFile: File? = null) {
    fun child(tag: String): EasElement? = children.find { it.tag == tag }
    fun value(tag: String): String = child(tag)?.text ?: throw MailProviderException(MailFailure.InvalidResponse)
}
internal fun eas(tag: String, vararg children: EasElement): EasElement = EasElement(tag, children = children.toList())
internal fun eas(tag: String, text: String): EasElement = EasElement(tag, text)

/** MS-ASWBXML token tables; kXML handles decoding. */
internal object EasWbxml {
    private val tags = mapOf(
        0 to mapOf(5 to "Sync", 6 to "Responses", 7 to "Add", 8 to "Change", 9 to "Delete", 10 to "Fetch", 11 to "SyncKey", 12 to "ClientId", 13 to "ServerId", 14 to "Status", 15 to "Collection", 16 to "Class", 18 to "CollectionId", 19 to "GetChanges", 20 to "MoreAvailable", 21 to "WindowSize", 22 to "Commands", 23 to "Options", 24 to "FilterType", 27 to "Conflict", 28 to "Collections", 29 to "ApplicationData", 30 to "DeletesAsMoves", 33 to "SoftDelete"),
        2 to mapOf(5 to "Attachment", 6 to "Attachments", 15 to "DateReceived", 20 to "Subject", 21 to "Read", 22 to "To", 23 to "Cc", 24 to "From", 58 to "Flag", 59 to "Status", 61 to "FlagType"),
        5 to mapOf(5 to "MoveItems", 6 to "Move", 7 to "SrcMsgId", 8 to "SrcFldId", 9 to "DstFldId", 10 to "Response", 11 to "Status", 12 to "DstMsgId"),
        7 to mapOf(7 to "DisplayName", 8 to "ServerId", 9 to "ParentId", 10 to "Type", 12 to "Status", 14 to "Changes", 15 to "Add", 16 to "Delete", 17 to "Update", 18 to "SyncKey", 22 to "FolderSync", 23 to "Count"),
        13 to mapOf(5 to "Ping", 7 to "Status", 8 to "HeartbeatInterval", 9 to "Folders", 10 to "Folder", 11 to "Id", 12 to "Class", 13 to "MaxFolders"),
        15 to mapOf(5 to "Search", 7 to "Store", 8 to "Name", 9 to "Query", 10 to "Options", 11 to "Range", 12 to "Status", 13 to "Response", 14 to "Result", 15 to "Properties", 16 to "Total", 19 to "And", 21 to "FreeText", 24 to "LongId", 25 to "RebuildResults"),
        16 to mapOf(5 to "DisplayName", 15 to "EmailAddress"),
        17 to mapOf(5 to "BodyPreference", 6 to "Type", 7 to "TruncationSize", 8 to "AllOrNone", 10 to "Body", 11 to "Data", 12 to "EstimatedDataSize", 13 to "Truncated", 14 to "Attachments", 15 to "Attachment", 16 to "DisplayName", 17 to "FileReference", 18 to "Method", 19 to "ContentId", 20 to "ContentLocation", 21 to "IsInline", 23 to "ContentType", 24 to "Preview"),
        20 to mapOf(5 to "ItemOperations", 6 to "Fetch", 7 to "Store", 8 to "Options", 11 to "Properties", 12 to "Data", 13 to "Status", 14 to "Response"),
        21 to mapOf(5 to "SendMail", 6 to "SmartForward", 7 to "SmartReply", 8 to "SaveInSentItems", 9 to "ReplaceMime", 11 to "Source", 12 to "FolderId", 13 to "ItemId", 15 to "Mime", 16 to "ClientId", 17 to "Status"),
        22 to mapOf(9 to "ConversationId"),
    )
    private fun table(page: Int): Array<String> = Array(59) { index -> "$page:${tags[page]?.get(index + 5) ?: "Unknown${index + 5}"}" }

    fun encode(root: EasElement): ByteArray = ByteArrayOutputStream().also { encode(root, it) }.toByteArray()

    fun encode(root: EasElement, output: OutputStream) {
        output.write(byteArrayOf(3, 1, 106, 0))
        var currentPage = 0
        fun length(size: Int) {
            var shift = 28
            while (shift > 0 && size ushr shift == 0) shift -= 7
            while (shift >= 0) {
                output.write((size ushr shift and 127) or if (shift > 0) 128 else 0)
                shift -= 7
            }
        }
        // kXML's serializer always uses a string table, which MS-ASWBXML forbids.
        fun write(node: EasElement) {
            val page = node.tag.substringBefore(':').toInt()
            val name = node.tag.substringAfter(':')
            val token = tags.getValue(page).entries.single { it.value == name }.key
            if (page != currentPage) { output.write(0); output.write(page); currentPage = page }
            val content = node.text.isNotEmpty() || node.opaque != null || node.opaqueFile != null || node.children.isNotEmpty()
            output.write(token or if (content) 64 else 0)
            if (node.text.isNotEmpty()) {
                if ('\u0000' in node.text) throw MailProviderException(MailFailure.InvalidResponse)
                output.write(3); output.write(node.text.toByteArray(Charsets.UTF_8)); output.write(0)
            }
            node.opaque?.let { output.write(0xc3); length(it.size); output.write(it) }
            node.opaqueFile?.let { file -> output.write(0xc3); length(Math.toIntExact(file.length())); file.inputStream().use { it.copyTo(output) } }
            node.children.forEach(::write)
            if (content) output.write(1)
        }
        write(root)
    }

    fun decode(bytes: ByteArray): EasElement = decodeStream(bytes.inputStream(), null)

    fun decodeAttachment(input: InputStream, output: OutputStream): EasElement = decodeStream(input, output)

    private fun decodeStream(source: InputStream, attachment: OutputStream?): EasElement {
        try {
            // MS-ASWBXML requires this header and no string table; validate before kXML allocates it.
            val raw = PushbackInputStream(source, 4)
            val header = ByteArray(4)
            for (index in header.indices) {
                val next = raw.read()
                if (next < 0) throw MailProviderException(MailFailure.InvalidResponse)
                header[index] = next.toByte()
            }
            if (!header.contentEquals(byteArrayOf(3, 1, 106, 0))) throw MailProviderException(MailFailure.InvalidResponse)
            raw.unread(header)
            val input = object : FilterInputStream(raw) {
                private var read = 0L
                override fun read(): Int = raw.read().also { if (it >= 0 && ++read > 16 * 1024 * 1024) throw IOException("WBXML metadata too large") }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = raw.read(buffer, offset, length).also {
                    if (it > 0) { read += it; if (read > 16 * 1024 * 1024) throw IOException("WBXML metadata too large") }
                }
            }
            var activeTag: String? = null
            val parser = object : WbxmlParser() {
                override fun parseWapExtension(id: Int): Any {
                    if (id != 0xc3) throw IOException("Unsupported WBXML extension")
                    var size = 0L
                    var count = 0
                    do {
                        val next = input.read()
                        if (next < 0 || ++count > 5) throw IOException("Invalid WBXML length")
                        size = (size shl 7) or (next and 127).toLong()
                        if (next and 128 == 0) break
                    } while (true)
                    if (size > 0xffff_ffffL) throw IOException("Invalid WBXML length")
                    if (attachment != null && activeTag == "20:Data") {
                        val buffer = ByteArray(8192)
                        var remaining = size
                        while (remaining > 0) {
                            val read = raw.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                            if (read < 0) throw IOException("Truncated WBXML data")
                            attachment.write(buffer, 0, read)
                            remaining -= read
                        }
                        return byteArrayOf()
                    }
                    if (size > 16 * 1024 * 1024) throw IOException("WBXML metadata too large")
                    return ByteArray(size.toInt()).also { bytes ->
                        var offset = 0
                        while (offset < bytes.size) {
                            val count = input.read(bytes, offset, bytes.size - offset)
                            if (count < 0) throw IOException("Truncated WBXML data")
                            offset += count
                        }
                    }
                }
            }.apply {
                for (page in 0..24) setTagTable(page, table(page))
                setInput(input, "UTF-8")
            }
            var elements = 0
            fun read(depth: Int): EasElement {
                if (depth > 64 || ++elements > 100_000) throw MailProviderException(MailFailure.InvalidResponse)
                val tag = parser.name
                val children = mutableListOf<EasElement>()
                val text = StringBuilder()
                val binary = ByteArrayOutputStream()
                var hasBinary = false
                while (true) {
                    activeTag = tag
                    when (parser.nextToken()) {
                        XmlPullParser.START_TAG -> children.add(read(depth + 1))
                        XmlPullParser.TEXT -> text.append(parser.text)
                        WbxmlParser.WAP_EXTENSION -> {
                            val data = parser.wapExtensionData as ByteArray
                            if (tag == "20:Data" || tag == "22:ConversationId") { binary.write(data); hasBinary = true }
                            else text.append(data.toString(Charsets.UTF_8))
                        }
                        XmlPullParser.END_TAG -> return EasElement(tag, text.toString(), children, if (hasBinary) binary.toByteArray() else null)
                        XmlPullParser.END_DOCUMENT -> throw MailProviderException(MailFailure.InvalidResponse)
                    }
                }
            }
            if (parser.nextTag() != XmlPullParser.START_TAG) throw MailProviderException(MailFailure.InvalidResponse)
            val root = read(0)
            if (parser.next() != XmlPullParser.END_DOCUMENT) throw MailProviderException(MailFailure.InvalidResponse)
            return root
        } catch (exception: IOException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
        catch (exception: XmlPullParserException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
        // kXML also reports malformed binary tokens with unchecked parser exceptions.
        catch (exception: RuntimeException) { throw MailProviderException(MailFailure.InvalidResponse, exception) }
    }
}
