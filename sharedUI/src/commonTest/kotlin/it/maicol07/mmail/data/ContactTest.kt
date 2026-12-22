package it.maicol07.mmail.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContactTest {
    private fun mail(id: String, sender: String, address: String, recipient: String = "", folder: Folder = Folder.Inbox) =
        Mail(id, sender, address, "Subject", "Body", folder, recipient = recipient)

    @Test fun suggestsCorrespondentsWrittenToFirstWithTheirNames() {
        val contacts = MailboxState(listOf(
            mail("1", "News", "news@example.com"), mail("2", "News", "news@example.com"),
            mail("3", "Me", "me@example.com", "ann@example.com, \"Rossi, Mario\" <mario@example.com>", Folder.Sent),
            mail("4", "Ann Lee", "Ann@example.com"),
            mail("5", "Spam", "spam@example.com", folder = Folder.Junk),
            mail("6", "Me", "me@example.com", "incomplete", Folder.Drafts),
        )).contacts()
        assertEquals(setOf("me@example.com", "ann@example.com", "mario@example.com", "news@example.com"), contacts.map { it.address }.toSet())
        assertEquals("news@example.com", contacts.last().address)
        assertEquals(listOf(Contact("Rossi, Mario", "mario@example.com")), contacts.matching("mario ross"))
        assertEquals("Ann Lee", contacts.matching("ANN").single().name)
        assertEquals(contacts, contacts.matching(""))
        assertEquals(listOf("ann@example.com", "new@example.com"),
            contacts.matching("ann").mergedWith(listOf(Contact("Ann", "ANN@example.com"), Contact("New", "new@example.com"))).map { it.address })
    }

    @Test fun splitsCompletedRecipientsFromTheTextBeingTyped() {
        assertEquals(emptyList<String>() to "ma", splitRecipients("ma"))
        assertEquals(emptyList<String>() to "Mario ", splitRecipients("Mario "))
        assertEquals(emptyList<String>() to "a@example.com", splitRecipients("a@example.com"))
        assertEquals(listOf("a@example.com") to "", splitRecipients("a@example.com,"))
        assertEquals(listOf("a@example.com") to "b", splitRecipients("Ann <a@example.com>; b"))
        assertEquals(listOf("a@example.com", "b@example.com") to "", splitRecipients("a@example.com, b@example.com "))
    }

    @Test fun mentionsStartAtAWordAndAddTheRecipientOnce() {
        assertEquals("", mentionQuery("Hi @", 4))
        assertEquals("ma", mentionQuery("Hi (@mario", 7))
        assertNull(mentionQuery("mail me@example.com", 19))
        assertNull(mentionQuery("Hi @mario there", 15))
        val contact = Contact("Mario Rossi", "mario@example.com")
        assertEquals("Hi @Mario Rossi , see" to 16, insertMention("Hi @ma, see", 6, contact))
        assertEquals("@mario@example.com " to 19, insertMention("@m", 2, contact.copy(name = "")))
        val draft = Draft("ann@example.com").withRecipient(contact.address)
        assertEquals("ann@example.com, mario@example.com", draft.recipient)
        assertEquals(draft, draft.withRecipient("MARIO@example.com"))
        assertEquals("", Draft(cc = "mario@example.com").withRecipient(contact.address).recipient)
    }
}
