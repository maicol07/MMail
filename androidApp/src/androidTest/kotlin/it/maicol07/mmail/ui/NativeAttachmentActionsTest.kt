@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER", "DEPRECATION")

package it.maicol07.mmail.ui

import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import it.maicol07.mmail.data.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeAttachmentActionsTest {
    @Test fun streamsFilesToPrivateCacheAndGrantsReadOnlyAccessForOpenAndShare() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "mail-attachments/actions-${UUID.randomUUID()}")
        var launched: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun getCacheDir(): File = directory
            override fun startActivity(intent: Intent) { launched = intent }
        }
        val native = NativeAttachments(context)
        val attachment = MailAttachment("file", "file.pdf", "application/pdf", size = 8192)
        try {
            val progress = CopyOnWriteArrayList<Long>()
            val file = native.download("account", attachment, progress::add) { target ->
                target.outputStream().use { it.write(ByteArray(8192) { -128 }) }
                delay(1_000)
            }
            assertEquals(8192L, progress.last())
            native.open(attachment, file)
            val open = launched!!
            assertEquals(Intent.ACTION_VIEW, open.action)
            assertEquals("application/pdf", open.type)
            assertEquals("content", open.data!!.scheme)
            assertTrue(open.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, open.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertEquals(open.data, open.clipData!!.getItemAt(0).uri)
            native.share(attachment, file)
            assertEquals(Intent.ACTION_CHOOSER, launched!!.action)
            val share = launched!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND, share.action)
            assertEquals(open.data, share.getParcelableExtra(Intent.EXTRA_STREAM))
            assertTrue(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, share.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val saved = File(directory, "saved.pdf").apply { writeBytes(byteArrayOf()) }
            val destination = FileProvider.getUriForFile(app, "${app.packageName}.attachments", saved)
            native.save(destination.toString()) { file }
            assertArrayEquals(file.readBytes(), saved.readBytes())
            var downloaded = false
            try {
                native.save("file:///invalid") { downloaded = true; file }
                fail("Expected an invalid destination error")
            } catch (exception: MailProviderException) { assertEquals(MailFailure.Rejected, exception.failure) }
            assertFalse(downloaded)
            val failure = MailProviderException(MailFailure.Network)
            try {
                native.save(destination.toString()) { throw failure }
                fail("Expected the download failure")
            } catch (exception: MailProviderException) { assertSame(failure, exception) }
            native.clear("account")
            assertFalse(file.exists())
            assertTrue(saved.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun deletesPartialFilesAfterFailedOrCancelledDownloads() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "mail-attachments/failure-${UUID.randomUUID()}")
        val context = object : ContextWrapper(app) { override fun getCacheDir(): File = directory }
        val native = NativeAttachments(context)
        val attachment = MailAttachment("file", "file.pdf", "application/pdf")
        try {
            try {
                native.download("account", attachment, {}) { it.writeText("partial"); throw IOException("Test failure") }
                fail("Expected a storage error")
            } catch (exception: MailProviderException) { assertEquals(MailFailure.Rejected, exception.failure) }
            assertFalse(directory.walkTopDown().any { it.isFile })
            try {
                native.download("account", attachment, {}) { it.writeText("partial"); throw CancellationException("Test cancellation") }
                fail("Expected cancellation")
            } catch (_: CancellationException) { }
            assertFalse(directory.walkTopDown().any { it.isFile })
        } finally { directory.deleteRecursively() }
    }
}
