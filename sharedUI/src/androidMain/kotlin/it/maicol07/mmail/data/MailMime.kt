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

internal fun outgoingMime(from: String, recipient: String, subject: String, body: String, replyMessageId: String?): ByteArray = ByteArrayOutputStream().also { output ->
    writeMime(from, recipient, subject, body, replyMessageId, emptyList(), output) { setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipient, true)) }
}.toByteArray()

/** Writes [draft] with [files] to [destination] without holding the attachments in memory. */
internal fun outgoingMime(from: String, draft: Draft, replyMessageId: String?, files: List<OutgoingFile>, destination: File) =
    destination.outputStream().buffered().use { output ->
        writeMime(from, draft.recipient, draft.subject, draft.body, replyMessageId, files, output) {
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(draft.recipient, true))
        }
    }

/** Drafts keep the recipient as typed, even when it is not a complete address yet. */
internal fun draftMime(from: String, recipient: String, subject: String, body: String, replyMessageId: String?): ByteArray = ByteArrayOutputStream().also { output ->
    writeMime(from, recipient, subject, body, replyMessageId, emptyList(), output) {
        if (recipient.isNotBlank()) setHeader("To", MimeUtility.fold(4, MimeUtility.encodeText(recipient.trim(), "UTF-8", null)))
    }
}.toByteArray()

private fun writeMime(
    from: String, recipient: String, subject: String, body: String, replyMessageId: String?,
    files: List<OutgoingFile>, output: OutputStream, recipients: MimeMessage.() -> Unit,
) {
    if (listOf(from, recipient, subject, replyMessageId.orEmpty()).any { '\r' in it || '\n' in it }) {
        throw MailProviderException(MailFailure.Rejected)
    }
    try {
        val message = MimeMessage(Session.getInstance(Properties())).apply {
            setFrom(InternetAddress(from, true))
            recipients()
            setSubject(subject, "UTF-8")
            if (files.isEmpty()) setText(body, "UTF-8")
            else setContent(MimeMultipart().apply {
                addBodyPart(MimeBodyPart().apply { setText(body, "UTF-8") })
                files.forEach { addBodyPart(attachmentPart(it)) }
            })
            sentDate = Date()
            replyMessageId?.let { setHeader("In-Reply-To", it); setHeader("References", it) }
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
