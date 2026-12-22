package it.maicol07.mmail.data

import java.util.Properties
import javax.mail.Session
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jsoup.Jsoup

class CompositionTest {
    private val signature = "<b>Ann</b><br><a href=\"https://example.com\">Example</a>"

    @Test fun signatureComesBeforeTheForwardedMessageInBothFormats() {
        val quote = Quote("Forwarded", "<table><tr><td>Forwarded</td></tr></table>")
        val html = Draft(subject = "Fwd").withContent(html = true, signature, quote = quote)
        assertEquals("\n\nAnn\nExample\n\nForwarded", html.body)
        val document = Jsoup.parse(html.htmlBody!!)
        assertEquals("Example", document.select(".mmail-signature a[href]").text())
        assertEquals("Forwarded", document.select(".mmail-signature ~ .mmail-quote td").text())
        val plain = Draft(subject = "Fwd").withContent(html = false, signature, quote = quote)
        assertEquals(html.body, plain.body)
        assertNull(plain.htmlBody)
    }

    @Test fun signatureAloneIsNotWrittenText() {
        val draft = Draft().withContent(html = true, signature)
        assertTrue(draft.isUntouched(draft.body))
        assertTrue(draft.copy(body = "Ann Example").isUntouched(draft.body))
        assertFalse(draft.copy(body = "Hi\n\nAnn\nExample").isUntouched(draft.body))
        assertFalse(draft.copy(subject = "Hi").isUntouched(draft.body))
        assertEquals("", Draft().withContent(html = true, "").htmlBody)
    }

    @Test fun typedTextIsEscaped() {
        assertEquals("<div>1 &lt; 2 &amp;<br>3</div><br><div class=\"mmail-signature\">$signature</div>",
            Draft().withContent(html = true, signature, "1 < 2 &\n3").htmlBody)
    }

    @Test fun quotesKeepLayoutAndImagesButNoActiveContent() {
        val html = quotableHtml("""<html><head><style>.a{color:red}</style></head><body bgcolor="#eeeeee" style="color:navy" onload="x()">
            <table><tr><td class="a">Cell</td></tr></table><img src="cid:logo"><img src="https://example.com/a.png"><script>x()</script></body></html>""")
        val quote = Jsoup.parse(html).body().child(0)
        assertEquals("background-color:#eeeeee;color:navy", quote.attr("style"))
        assertEquals(listOf("cid:logo", "https://example.com/a.png"), quote.select("img").map { it.attr("src") })
        assertEquals("Cell", quote.select("td.a").text())
        assertTrue(".a{color:red}" in quote.select("style").html())
        assertTrue(quote.select("script,[onload]").isEmpty())
    }

    @Test fun htmlMessagesCarryAPlainTextAlternative() {
        val draft = Draft("to@example.com", "Subject", "Città", htmlBody = "<b>Città</b>")
        val message = MimeMessage(Session.getInstance(Properties()), outgoingMime("me@example.com", draft, null).inputStream())
        assertTrue(message.contentType.startsWith("multipart/alternative"))
        val parts = message.content as MimeMultipart
        assertEquals(listOf("text/plain", "text/html"), (0 until parts.count).map { parts.getBodyPart(it).contentType.substringBefore(';') })
        assertEquals(listOf("Città", "<b>Città</b>"), (0 until parts.count).map { parts.getBodyPart(it).content.toString().trim() })
    }

    @Test fun signaturesArePersistedPerAccountAndRemovedOnSignOut() {
        val saved = mutableMapOf("b" to "B")
        val cleared = mutableListOf<String>()
        val storage = ComposerStorage(saved.toMap(), { id, html -> if (html == null) saved.remove(id) else saved[id] = html },
            stash = { _, _ -> "" }, unstash = { _, _ -> null }, clearStash = { cleared += it })
        storage.updateSignature("a", "A")
        assertEquals(mapOf("a" to "A", "b" to "B"), saved.toMap())
        storage.removeAccount("a")
        assertEquals("" to "B", storage.signature("a") to storage.signature("b"))
        assertEquals(mapOf("b" to "B"), saved.toMap())
        assertEquals(listOf("a"), cleared)
    }
}
