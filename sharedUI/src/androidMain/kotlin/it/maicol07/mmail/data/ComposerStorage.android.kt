package it.maicol07.mmail.data

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private val STASH_LIFETIME = TimeUnit.DAYS.toMillis(7)

internal fun loadComposerStorage(context: Context): ComposerStorage {
    val preferences = context.getSharedPreferences("signatures", Context.MODE_PRIVATE)
    val stash = File(context.noBackupFilesDir, "composer")
    fun directory(accountId: String) = File(stash, sha256(accountId))
    return ComposerStorage(
        signatures = preferences.all.mapNotNull { (id, html) -> (html as? String)?.let { id to it } }.toMap(),
        saveSignature = { id, html -> preferences.edit().putString(id, html).apply() },
        stash = { id, content ->
            val expired = System.currentTimeMillis() - STASH_LIFETIME
            stash.walkBottomUp().filter { it.isFile && it.lastModified() < expired }.forEach(File::delete)
            sha256(content).also { key -> File(directory(id).apply { mkdirs() }, key).writeText(content) }
        },
        unstash = { id, key -> File(directory(id), key).takeIf(File::exists)?.readText() },
        clearStash = { id -> directory(id).deleteRecursively() },
    )
}

/** Fills a reply written outside the composer, following the format preference; without a signature it stays plain text. */
fun Draft.withSignedText(context: Context, accountId: String, text: String): Draft {
    val signature = loadComposerStorage(context).signature(accountId)
    if (signature.isBlank()) return copy(body = text)
    return withContent(loadRenderingPreferences(context).options.htmlComposer, signature, text)
}

private fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

@Composable
actual fun rememberComposerStorage(): ComposerStorage {
    val context = LocalContext.current.applicationContext
    return remember(context) { loadComposerStorage(context) }
}
