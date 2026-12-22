package it.maicol07.mmail.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Device storage of the composer, keyed by account ID and cleared on sign-out. */
class ComposerStorage(
    signatures: Map<String, String>,
    private val saveSignature: (accountId: String, html: String?) -> Unit,
    /** Stores content too large for the saved instance state and returns its key. */
    val stash: (accountId: String, content: String) -> String,
    val unstash: (accountId: String, key: String) -> String?,
    private val clearStash: (accountId: String) -> Unit,
) {
    private var signatures: Map<String, String> by mutableStateOf(signatures)

    /** The HTML signature of [accountId], empty when unset. */
    fun signature(accountId: String?): String = signatures[accountId].orEmpty()

    fun updateSignature(accountId: String, html: String) {
        saveSignature(accountId, html.ifBlank { null })
        signatures = if (html.isBlank()) signatures - accountId else signatures + (accountId to html)
    }

    fun removeAccount(accountId: String) {
        updateSignature(accountId, "")
        clearStash(accountId)
    }
}

@Composable
expect fun rememberComposerStorage(): ComposerStorage
