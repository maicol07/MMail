package it.maicol07.mmail.ui

import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class AttachmentFileProviderTest {
    @Test fun sharesOnlyTheAttachmentCacheAndPreservesBinaryContent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "mail-attachments/test-${UUID.randomUUID()}")
        val outside = File(context.cacheDir, "outside-${UUID.randomUUID()}.txt")
        val bytes = byteArrayOf(0, -1, -128, 42)
        try {
            assertTrue(directory.mkdirs())
            val file = File(directory, "file.pdf").apply { writeBytes(bytes) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
            assertEquals("content", uri.scheme)
            assertEquals("application/pdf", context.contentResolver.getType(uri))
            context.contentResolver.openInputStream(uri)!!.use { assertArrayEquals(bytes, it.readBytes()) }
            outside.writeText("private")
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(context, "${context.packageName}.attachments", outside)
            }
            val provider = context.packageManager.resolveContentProvider("${context.packageName}.attachments", 0)!!
            assertFalse(provider.exported)
            assertTrue(provider.grantUriPermissions)
        } finally {
            directory.deleteRecursively()
            outside.delete()
        }
    }
}
