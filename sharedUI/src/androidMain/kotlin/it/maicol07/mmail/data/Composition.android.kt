package it.maicol07.mmail.data

import it.maicol07.mmail.ui.components.cleanEmail
import org.jsoup.nodes.Element

actual fun htmlToText(html: String): String = readableText(html)

actual fun quotableHtml(html: String): String {
    val body = cleanEmail(html).body()
    val quote = Element("div")
    // Body attributes carry the message's colors and direction, but the new message has its own body.
    listOf("class", "dir", "lang").filter(body::hasAttr).forEach { quote.attr(it, body.attr(it)) }
    val background = body.attr("bgcolor").takeIf { it.isNotBlank() }?.let { "background-color:$it;" }.orEmpty()
    (background + body.attr("style")).takeIf { it.isNotBlank() }?.let { quote.attr("style", it) }
    return "${quote.outerHtml().removeSuffix("</div>")}${body.html()}</div>"
}
