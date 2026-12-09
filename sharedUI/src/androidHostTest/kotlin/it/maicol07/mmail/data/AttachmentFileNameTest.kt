package it.maicol07.mmail.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AttachmentFileNameTest {
    @Test fun removesPathsAndControlCharactersAndBoundsUtf8Names() {
        assertEquals("file.pdf", attachmentFileName("../../private/file.pdf"))
        assertEquals("file.pdf", attachmentFileName("..\\private\\file.pdf"))
        assertEquals("bad_name_.pdf", attachmentFileName("bad\u0000name:.pdf"))
        for (name in listOf("", ".", "..", "folder/")) assertEquals("attachment", attachmentFileName(name))
        val longName = attachmentFileName("界".repeat(200) + ".pdf")
        assertTrue(longName.toByteArray().size < 255)
        assertTrue(longName.endsWith(".pdf"))
    }
}
