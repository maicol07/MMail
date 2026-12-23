package it.maicol07.mmail.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Date
import java.util.Properties
import javax.activation.DataHandler
import javax.activation.DataSource
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.internet.MimeUtility

/** Bcc stays in the message for the provider's server, which delivers to it and removes it from what recipients get. */
private val recipientFields = listOf(
    Message.RecipientType.TO to Draft::recipient, Message.RecipientType.CC to Draft::cc, Message.RecipientType.BCC to Draft::bcc,
)

internal fun outgoingMime(from: String, draft: Draft, replyMessageId: String?): ByteArray = ByteArrayOutputStream().also { output ->
    writeMime(from, draft, replyMessageId, emptyList(), output) { setRecipients(draft) }
}.toByteArray()

/** Writes [draft] with [files] to [destination] without holding the attachments in memory. */
internal fun outgoingMime(from: String, draft: Draft, replyMessageId: String?, files: List<OutgoingFile>, destination: File) =
    destination.outputStream().buffered().use { output ->
        writeMime(from, draft, replyMessageId, files, output) { setRecipients(draft) }
    }

private fun MimeMessage.setRecipients(draft: Draft) = recipientFields.forEach { (type, field) ->
    setRecipients(type, InternetAddress.parse(recipientAddresses(field(draft)).joinToString(","), true))
}

/** Drafts keep the recipients as typed, even when they are not complete addresses yet. */
internal fun draftMime(from: String, draft: Draft, replyMessageId: String?): ByteArray = ByteArrayOutputStream().also { output ->
    writeMime(from, draft, replyMessageId, emptyList(), output) {
        recipientFields.forEach { (type, field) ->
            val value = field(draft).trim()
            if (value.isNotEmpty()) setHeader(type.toString(), MimeUtility.fold(type.toString().length + 2, MimeUtility.encodeText(value, "UTF-8", null)))
        }
    }
}.toByteArray()

/** [references] are the space-separated Message-IDs of the thread, ending with the one being answered. */
private fun writeMime(
    from: String, draft: Draft, references: String?,
    files: List<OutgoingFile>, output: OutputStream, recipients: MimeMessage.() -> Unit,
) {
    if (listOf(from, draft.recipient, draft.cc, draft.bcc, draft.subject, references.orEmpty()).any { '\r' in it || '\n' in it }) {
        throw MailProviderException(MailFailure.Rejected)
    }
    try {
        // JavaMail takes the domain of the Message-ID from mail.from.
        val message = MimeMessage(Session.getInstance(Properties().apply { setProperty("mail.from", from) })).apply {
            setFrom(InternetAddress(from, true))
            recipients()
            setSubject(draft.subject, "UTF-8")
            val alternatives = draft.htmlBody?.let { html ->
                // Clients show the last alternative they support.
                MimeMultipart("alternative").apply {
                    addBodyPart(MimeBodyPart().apply { setText(draft.body, "UTF-8") })
                    addBodyPart(MimeBodyPart().apply { setText(html, "UTF-8", "html") })
                }
            }
            if (files.isEmpty()) alternatives?.let(::setContent) ?: setText(draft.body, "UTF-8")
            else setContent(MimeMultipart().apply {
                addBodyPart(MimeBodyPart().apply { alternatives?.let(::setContent) ?: setText(draft.body, "UTF-8") })
                files.forEach { addBodyPart(attachmentPart(it)) }
            })
            sentDate = Date()
            references?.let { setHeader("In-Reply-To", it.substringAfterLast(' ')); setHeader("References", MimeUtility.fold("References: ".length, it)) }
            saveChanges()
        }
        message.writeTo(output)
    } catch (exception: MessagingException) {
        throw MailProviderException(MailFailure.Rejected, exception)
    }
}

private fun attachmentPart(attachment: OutgoingFile) = MimeBodyPart().apply {
    // JavaMail parses message/* and multipart/* parts instead of copying their bytes.
    val type = attachment.contentType.takeUnless { it.startsWith("message/") || it.startsWith("multipart/") } ?: "application/octet-stream"
    dataHandler = DataHandler(object : DataSource {
        override fun getInputStream(): InputStream = attachment.file.inputStream()
        override fun getOutputStream(): OutputStream = throw UnsupportedOperationException()
        override fun getContentType(): String = type
        override fun getName(): String = attachment.name
    })
    disposition = Part.ATTACHMENT
    fileName = attachment.name
    // Text encodings would normalize line endings; Base64 keeps every byte.
    setHeader("Content-Transfer-Encoding", "base64")
}

/** A malformed From header keeps its raw text as the sender instead of failing the whole page. */
internal fun senderAddress(value: String): Pair<String, String> {
    try {
        val address = InternetAddress.parse(value, false).firstOrNull() ?: return "" to ""
        return (address.personal ?: address.address) to address.address
    } catch (_: javax.mail.internet.AddressException) {
        return value to ""
    }
}
