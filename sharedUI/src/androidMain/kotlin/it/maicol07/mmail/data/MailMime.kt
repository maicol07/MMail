package it.maicol07.mmail.data

import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Properties
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

internal fun outgoingMime(from: String, recipient: String, subject: String, body: String, replyMessageId: String?): ByteArray {
    if (listOf(from, recipient, subject, replyMessageId.orEmpty()).any { '\r' in it || '\n' in it }) {
        throw MailProviderException(MailFailure.Rejected)
    }
    try {
        val message = MimeMessage(Session.getInstance(Properties())).apply {
            setFrom(InternetAddress(from, true))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipient, true))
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
