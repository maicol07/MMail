package it.maicol07.mmail.data

import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Properties
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility

internal fun outgoingMime(from: String, recipient: String, subject: String, body: String, replyMessageId: String?): ByteArray =
    mime(from, recipient, subject, body, replyMessageId) { setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipient, true)) }

/** Drafts keep the recipient as typed, even when it is not a complete address yet. */
internal fun draftMime(from: String, recipient: String, subject: String, body: String, replyMessageId: String?): ByteArray =
    mime(from, recipient, subject, body, replyMessageId) {
        if (recipient.isNotBlank()) setHeader("To", MimeUtility.fold(4, MimeUtility.encodeText(recipient.trim(), "UTF-8", null)))
    }

private fun mime(from: String, recipient: String, subject: String, body: String, replyMessageId: String?, recipients: MimeMessage.() -> Unit): ByteArray {
    if (listOf(from, recipient, subject, replyMessageId.orEmpty()).any { '\r' in it || '\n' in it }) {
        throw MailProviderException(MailFailure.Rejected)
    }
    try {
        val message = MimeMessage(Session.getInstance(Properties())).apply {
            setFrom(InternetAddress(from, true))
            recipients()
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
            sentDate = Date()
            replyMessageId?.let { setHeader("In-Reply-To", it); setHeader("References", it) }
            saveChanges()
        }
        return ByteArrayOutputStream().also { message.writeTo(it) }.toByteArray()
    } catch (exception: MessagingException) {
        throw MailProviderException(MailFailure.Rejected, exception)
    }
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
