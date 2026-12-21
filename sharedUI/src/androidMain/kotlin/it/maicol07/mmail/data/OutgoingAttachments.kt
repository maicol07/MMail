package it.maicol07.mmail.data

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class OutgoingFile(val name: String, val contentType: String, val file: File)

/** Local copies of the attachments being sent; [directory] also holds the request bodies built from them. */
internal class StagedAttachments(val directory: File, val files: List<OutgoingFile>)

/**
 * Copies [attachments] into [directory] before [send], so an unreadable or oversized document fails before the message
 * is transferred and a document edited meanwhile cannot corrupt the upload. The directory is always removed.
 */
internal suspend fun withStagedAttachments(
    directory: File, attachments: List<OutgoingAttachment>, maxBytes: Long,
    open: (String) -> InputStream?, send: suspend (StagedAttachments) -> Unit,
): Unit = withContext(Dispatchers.IO) {
    try {
        if (attachments.any { (it.size ?: 0) > maxBytes }) throw MailProviderException(MailFailure.AttachmentTooLarge)
        // Leftovers of a send interrupted by process death.
        directory.deleteRecursively()
        if (!directory.mkdirs()) throw IOException("Cannot create outgoing attachment directory")
        val files = attachments.mapIndexed { index, attachment ->
            val file = File(directory, "attachment-$index")
            val input = open(attachment.uri) ?: throw FileNotFoundException("Cannot open attachment")
            input.use { source -> file.outputStream().use { copyLimited(source, it, maxBytes) } }
            OutgoingFile(attachment.name, attachment.contentType, file)
        }
        send(StagedAttachments(directory, files))
    // MailHttp maps transport failures, so only local file access reaches these handlers.
    } catch (exception: IOException) {
        throw MailProviderException(MailFailure.AttachmentUnreadable, exception)
    } catch (exception: SecurityException) {
        throw MailProviderException(MailFailure.AttachmentUnreadable, exception)
    } finally {
        directory.deleteRecursively()
    }
}

/** The declared size of a document can be missing or wrong, so the limit also applies while copying. */
private suspend fun copyLimited(input: InputStream, output: OutputStream, maxBytes: Long) {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count == -1) return
        total += count
        if (total > maxBytes) throw MailProviderException(MailFailure.AttachmentTooLarge)
        output.write(buffer, 0, count)
    }
}
