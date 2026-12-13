package it.maicol07.mmail.ui.components

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun faviconUsesDomainAndRegistrableFallbackWhileExcludingPersonalProvidersAndInvalidHosts() {
        assertEquals(
            listOf("https://www.google.com/s2/favicons?domain=example.com&sz=128"),
            faviconUrls(" sender@Example.COM ").map { it.toString() },
        )
        assertEquals(
            listOf(
                "https://www.google.com/s2/favicons?domain=email.apple.com&sz=128",
                "https://www.google.com/s2/favicons?domain=apple.com&sz=128",
            ),
            faviconUrls("noreply@email.apple.com").map { it.toString() },
        )
        assertEquals(
            listOf(
                "https://www.google.com/s2/favicons?domain=mail.bbc.co.uk&sz=128",
                "https://www.google.com/s2/favicons?domain=bbc.co.uk&sz=128",
            ),
            faviconUrls("news@mail.bbc.co.uk").map { it.toString() },
        )
        assertEquals(
            listOf("https://www.google.com/s2/favicons?domain=user.github.io&sz=128"),
            faviconUrls("sender@user.github.io").map { it.toString() },
        )
        for (address in listOf(
            "sender@gmail.com", "sender@mail.gmail.com", "sender@OUTLOOK.COM",
            "invalid", "sender@example.com/evil", "sender@127.0.0.1", "sender@co.uk", "sender@a..b.com",
        )) {
            assertTrue(faviconUrls(address).isEmpty(), "Expected no favicon URLs for $address")
        }
    }
}
