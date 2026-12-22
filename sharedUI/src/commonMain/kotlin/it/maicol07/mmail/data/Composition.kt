package it.maicol07.mmail.data

/** Readable text of an HTML [html] fragment or document, used as the plain-text alternative. */
expect fun htmlToText(html: String): String

/** Makes a received HTML document safe to embed in a new message, keeping its styles, tables and images. */
expect fun quotableHtml(html: String): String

fun textToHtml(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    .replace("\r\n", "\n").replace("\n", "<br>")

/** The message being forwarded, in both formats. */
data class Quote(val text: String, val html: String)

/** Fills an outgoing message with [text], the HTML [signature] and the forwarded [quote], as HTML when [html] is set. */
fun Draft.withContent(html: Boolean, signature: String, text: String = "", quote: Quote? = null): Draft {
    val signatureText = htmlToText(signature)
    val body = listOf(text, signatureText, quote?.text.orEmpty())
        .filterIndexed { index, part -> index == 0 || part.isNotBlank() }.joinToString("\n\n")
    if (!html) return copy(body = body, htmlBody = null)
    val signed = signature.isNotBlank()
    if (!signed && quote == null) return copy(body = body, htmlBody = textToHtml(text))
    return copy(body = body, htmlBody = buildString {
        append("<div>${textToHtml(text).ifEmpty { "<br>" }}</div>")
        if (signed) append("<br><div class=\"mmail-signature\">$signature</div>")
        if (quote != null) append("<br><div class=\"mmail-quote\">${quote.html}</div>")
    })
}

/** Whether nothing was written besides the [inserted] content, such as the signature. */
fun Draft.isUntouched(inserted: String): Boolean {
    fun String.letters() = filterNot { it.isWhitespace() }
    return copy(body = if (body.letters() == inserted.letters()) "" else body).isBlank
}
