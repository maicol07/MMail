package it.maicol07.mmail.data

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PROGRESS_INTERVAL_MS = 200L

class AttachmentFileProvider : FileProvider()

/** Lists, downloads and hands attachments to Android through one per-account private cache. */
abstract class NativeAttachmentProvider(context: Context) : AccountMailProvider {
    private val resolver = context.applicationContext.contentResolver
    private val outgoing = File(context.applicationContext.cacheDir, "mail-outgoing")
    private val attachments = NativeAttachments(context.applicationContext)
    protected abstract suspend fun listAttachments(mail: Mail): List<MailAttachment>
    protected abstract suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File)
    /** The HTTPS address of a [MailAttachment.cloudLink]. */
    protected open suspend fun cloudAttachmentUrl(mail: Mail, attachment: MailAttachment): String = throw MailProviderException(MailFailure.Rejected)

    /** Stages the attachments, each at most [maxBytes], for [send]. */
    internal suspend fun staged(attachments: List<OutgoingAttachment>, maxBytes: Long, send: suspend (StagedAttachments) -> Unit) =
        withStagedAttachments(outgoing, attachments, maxBytes, { resolver.openInputStream(Uri.parse(it)) }, send)

    /** Removes the active account's cached attachments; call before the account is forgotten. */
    protected suspend fun clearAttachments() {
        activeAccount?.let { attachments.clear("${kind.name}:${it.id}") }
    }

    override suspend fun loadAttachments(mail: Mail): List<MailAttachment> = withContext(Dispatchers.IO) {
        listAttachments(mail).map { it.copy(contentType = attachmentMimeType(it)) }
    }
    override suspend fun openAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) =
        if (attachment.cloudLink) attachments.openLink(cloudAttachmentUrl(mail, attachment))
        else attachments.open(attachment, download(mail, attachment, onProgress))
    override suspend fun shareAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) = attachments.share(attachment, download(mail, attachment, onProgress))
    override suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String, onProgress: (Long) -> Unit) {
        attachments.save(destination) { download(mail, attachment, onProgress) }
    }
    override suspend fun cacheAttachment(mail: Mail, attachment: MailAttachment): String = download(mail, attachment) {}.path

    private suspend fun download(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit): File {
        val account = activeAccount ?: throw MailProviderException(MailFailure.Authentication)
        return attachments.download("${kind.name}:${account.id}", attachment, onProgress) { downloadAttachment(mail, attachment, it) }
    }
}

internal class NativeAttachments(private val context: Context) {
    private val root = File(context.cacheDir, "mail-attachments")
    private fun accountDirectory(account: String): File = File(root,
        MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) })

    suspend fun clear(account: String) = withContext(Dispatchers.IO) {
        try {
            if (!accountDirectory(account).deleteRecursively()) throw IOException("Cannot clear attachment cache")
        } catch (exception: IOException) { throw MailProviderException(MailFailure.Rejected, exception) }
    }

    suspend fun download(account: String, attachment: MailAttachment, onProgress: (Long) -> Unit, transfer: suspend (File) -> Unit): File = withContext(Dispatchers.IO) {
        var file: File? = null
        var complete = false
        try {
            prune(null)
            val directory = File(accountDirectory(account), UUID.randomUUID().toString())
            if (!directory.mkdirs()) throw IOException("Cannot create attachment cache")
            val target = File(directory, attachmentFileName(attachment.name))
            file = target
            coroutineScope {
                // Every provider streams into the target, so its size is the progress; polling also throttles UI updates.
                val progress = launch {
                    while (true) {
                        delay(PROGRESS_INTERVAL_MS)
                        onProgress(target.length())
                    }
                }
                try { transfer(target) } finally { progress.cancel() }
            }
            prune(target)
            complete = true
            target
        } catch (exception: IOException) {
            throw MailProviderException(MailFailure.Rejected, exception)
        } finally {
            // Failed and cancelled transfers must never leave a partial attachment behind.
            if (!complete) { file?.delete(); file?.parentFile?.delete() }
        }
    }

    private fun prune(current: File?) {
        val files = root.walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }.toList()
        var total = files.sumOf { it.length() }
        val expired = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        for (old in files) {
            if (old != current && (old.lastModified() < expired || total > 50L * 1024 * 1024)) {
                val size = old.length()
                if (!old.delete()) throw IOException("Cannot prune attachment cache")
                total -= size
            }
        }
        root.walkBottomUp().filter { it.isDirectory && it.list()?.isEmpty() == true }.forEach {
            if (!it.delete()) throw IOException("Cannot prune attachment cache directory")
        }
    }

    suspend fun save(destination: String, download: suspend () -> File) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(destination)
        if (uri.scheme != "content") throw MailProviderException(MailFailure.Rejected)
        try {
            val file = download()
            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                file.inputStream().use { it.copyTo(output) }
            } ?: throw IOException("Cannot open destination document")
        } catch (exception: IOException) {
            removeIncompleteDocument(uri, exception)
            throw MailProviderException(MailFailure.Rejected, exception)
        } catch (exception: SecurityException) {
            removeIncompleteDocument(uri, exception)
            throw MailProviderException(MailFailure.Rejected, exception)
        } catch (exception: MailProviderException) {
            removeIncompleteDocument(uri, exception)
            throw exception
        } catch (exception: CancellationException) {
            withContext(NonCancellable) { removeIncompleteDocument(uri, exception) }
            throw exception
        }
    }

    private fun removeIncompleteDocument(uri: Uri, cause: Throwable) {
        try {
            if (!DocumentsContract.deleteDocument(context.contentResolver, uri)) cause.addSuppressed(IOException("Cannot remove incomplete document"))
        } catch (cleanup: IOException) { cause.addSuppressed(cleanup) }
        catch (cleanup: SecurityException) { cause.addSuppressed(cleanup) }
        catch (cleanup: UnsupportedOperationException) { cause.addSuppressed(cleanup) }
        catch (cleanup: IllegalArgumentException) { cause.addSuppressed(cleanup) }
    }

    fun open(attachment: MailAttachment, file: File) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri(file), attachmentMimeType(attachment))
        grantRead(intent, file)
        launch(intent)
    }

    fun openLink(url: String) = launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))

    fun share(attachment: MailAttachment, file: File) {
        val intent = Intent(Intent.ACTION_SEND).setType(attachmentMimeType(attachment)).putExtra(Intent.EXTRA_STREAM, uri(file))
        grantRead(intent, file)
        val chooser = Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(chooser) }
        catch (exception: ActivityNotFoundException) { throw MailProviderException(MailFailure.NoAttachmentApp, exception) }
    }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)

    private fun grantRead(intent: Intent, file: File) {
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("", uri(file))
    }

    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(intent) }
        catch (exception: ActivityNotFoundException) { throw MailProviderException(MailFailure.NoAttachmentApp, exception) }
    }
}

internal fun attachmentMimeType(attachment: MailAttachment): String {
    return attachment.contentType.substringBefore(';').trim().lowercase().takeIf {
        it != "application/octet-stream" && it.matches(Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+"))
    } ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(attachment.name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
}

internal fun attachmentFileName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\')
    .map { if (it.isISOControl() || it in ":*?\"<>|") '_' else it }.joinToString("")
    .takeLast(60).takeUnless { it.isBlank() || it == "." || it == ".." } ?: "attachment"
