package it.maicol07.mmail.ui.components

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse

class AvatarUrlsTest {
    @Test
    fun gravatarHashesNormalizedAddressesAndRequestsNoPlaceholder() {
        val address = "sender@example.com"
        val expected = MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
        val url = gravatarUrl(" Sender@Example.COM ")
        assertEquals("https", url.scheme)
        assertEquals("/avatar/$expected", url.encodedPath)
        assertEquals("404", url.queryParameter("d"))
        assertFalse(url.toString().contains(address))
    }

    @Test
    fun faviconUsesOnlyDomainAndExcludesPersonalMailProvidersAndInvalidHosts() {
        val url = faviconUrl("sender@Example.COM")!!
        assertEquals("https://www.google.com/s2/favicons?domain=example.com&sz=128", url.toString())
        for (address in listOf("sender@gmail.com", "sender@OUTLOOK.COM", "invalid", "sender@example.com/evil", "sender@127.0.0.1")) {
            assertNull(faviconUrl(address))
        }
    }
}
