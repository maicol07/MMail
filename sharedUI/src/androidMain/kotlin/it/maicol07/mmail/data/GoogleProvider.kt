package it.maicol07.mmail.data

import android.accounts.Account
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import java.lang.ref.WeakReference
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Works from any context; interactive authorization needs an Activity attached through [attachActivity]. */
class GoogleProvider(context: Context) : NativeAttachmentProvider(context) {
    private val context = context.applicationContext
    private var activityReference = WeakReference<ComponentActivity>(null)
    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var pending: CancellableContinuation<AuthorizationResult>? = null
    private val preferences = context.getSharedPreferences("google_accounts", 0)
    private val authorization = Identity.getAuthorizationClient(context)
    private val scopes = listOf(Scope("https://www.googleapis.com/auth/gmail.modify"))
    /** Requested at sign-in; mail works without them, so renewing the mail token never asks for them. */
    private val contactScopes = listOf(
        Scope("https://www.googleapis.com/auth/contacts.readonly"), Scope("https://www.googleapis.com/auth/contacts.other.readonly"),
    )
    private val directoryScopes = listOf(Scope("https://www.googleapis.com/auth/directory.readonly"))
    /** Accounts whose contact search cache Google was asked to refresh. */
    private val preparedContacts = mutableSetOf<String>()
    private val tokens = mutableMapOf<String, Pair<String, Long>>()
    private val tokenMutex = Mutex()
    private var selected: String? = null
    override val kind = ProviderKind.Google
    override val configured = true
    override val accounts: List<MailAccount> get() = preferences.getStringSet("accounts", emptySet()).orEmpty().sorted().map { MailAccount(it, it, kind) }
    override val activeAccount: MailAccount? get() = accounts.find { it.id == selected }
    private val client = GmailClient(token = { accessToken(selected ?: throw MailProviderException(MailFailure.Authentication)) }, address = { selected ?: throw MailProviderException(MailFailure.Authentication) })

    /** A rejected token is evicted so the next operation authorizes again instead of reusing it until expiry. */
    private suspend fun <T> gmail(operation: suspend GmailClient.() -> T): T {
        val account = selected
        try {
            return client.operation()
        } catch (exception: MailProviderException) {
            if (exception.failure == MailFailure.Authentication && account != null) tokenMutex.withLock { tokens.remove(account) }
            throw exception
        }
    }

    private fun requiredToken(result: AuthorizationResult): String {
        if ("https://www.googleapis.com/auth/gmail.modify" !in result.grantedScopes) throw MailProviderException(MailFailure.Authentication)
        return result.accessToken ?: throw MailProviderException(MailFailure.Authentication)
    }

    fun attachActivity(activity: ComponentActivity) {
        activityReference = WeakReference(activity)
        launcher = activity.activityResultRegistry.register("google-authorization", activity, ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val continuation = pending
            pending = null
            if (continuation?.isActive == true) {
                try {
                    continuation.resume(authorization.getAuthorizationResultFromIntent(result.data))
                } catch (exception: ApiException) {
                    Log.w("MMail", "operation=googleAuthorization state=failed code=${exception.statusCode} resultCode=${result.resultCode}")
                    if (exception.statusCode == CommonStatusCodes.CANCELED) continuation.cancel()
                    else continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
                }
            }
        }
    }

    private suspend fun authorize(address: String?): AuthorizationResult = withContext(Dispatchers.Main) {
        if (pending != null) throw MailProviderException(MailFailure.Authentication)
        suspendCancellableCoroutine { continuation ->
            pending = continuation
            continuation.invokeOnCancellation { if (pending === continuation) pending = null }
            val request = AuthorizationRequest.builder().setRequestedScopes(if (address == null) scopes + contactScopes + directoryScopes else scopes).apply {
                if (address == null) setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
                else setAccount(Account(address, "com.google"))
            }.build()
            authorization.authorize(request).addOnSuccessListener { result ->
                if (pending !== continuation || !continuation.isActive) return@addOnSuccessListener
                if (result.hasResolution()) {
                    val intent = result.pendingIntent
                    val currentLauncher = launcher
                    if (intent == null || currentLauncher == null) {
                        pending = null
                        continuation.resumeWithException(MailProviderException(MailFailure.Authentication))
                    } else currentLauncher.launch(IntentSenderRequest.Builder(intent).build())
                } else {
                    pending = null
                    continuation.resume(result)
                }
            }.addOnFailureListener { exception ->
                if (pending === continuation && continuation.isActive) {
                    Log.w("MMail", "operation=googleAuthorization state=failed code=${(exception as? ApiException)?.statusCode} cause=${exception.javaClass.simpleName}")
                    pending = null
                    val offline = (exception as? ApiException)?.statusCode == CommonStatusCodes.NETWORK_ERROR
                    continuation.resumeWithException(MailProviderException(if (offline) MailFailure.Network else MailFailure.Authentication, exception))
                }
            }
        }
    }

    private suspend fun accessToken(address: String): String = tokenMutex.withLock {
        tokens[address]?.let { (token, acquired) -> if (SystemClock.elapsedRealtime() - acquired < 45 * 60_000) return@withLock token }
        val token = requiredToken(authorize(address))
        tokens[address] = token to SystemClock.elapsedRealtime()
        token
    }

    /** Null when the account has not allowed [scopes]; never shows a consent screen. */
    private suspend fun contactsToken(address: String, scopes: List<Scope>): String? = suspendCancellableCoroutine { continuation ->
        authorization.authorize(AuthorizationRequest.builder().setRequestedScopes(scopes).setAccount(Account(address, "com.google")).build())
            .addOnSuccessListener { if (continuation.isActive) continuation.resume(if (it.hasResolution()) null else it.accessToken) }
            .addOnFailureListener { exception ->
                Log.w("MMail", "operation=googleContactsAuthorization state=failed code=${(exception as? ApiException)?.statusCode}")
                if (continuation.isActive) continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
            }
    }

    private suspend fun clearRejectedToken(token: String) {
        tokenMutex.withLock { tokens.entries.removeAll { it.value.first == token } }
        suspendCancellableCoroutine { continuation ->
            authorization.clearToken(ClearTokenRequest.builder().setToken(token).build())
                .addOnSuccessListener {
                    Log.d("MMail", "operation=googleTokenCache state=cleared")
                    if (continuation.isActive) continuation.resume(Unit)
                }.addOnFailureListener { exception ->
                    Log.w("MMail", "operation=googleTokenCache state=failed code=${(exception as? ApiException)?.statusCode}")
                    if (continuation.isActive) continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
                }
        }
    }
    override suspend fun restoreAccount(): String? {
        selected = preferences.getString("selected", null)?.takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id
        return selected
    }
    override suspend fun signIn(): String {
        var phase = "authorization"
        var authorizedToken: String? = null
        Log.d("MMail", "operation=googleSignIn state=started")
        try {
            val token = requiredToken(authorize(null))
            authorizedToken = token
            phase = "profile"
            Log.d("MMail", "operation=googleSignIn state=authorized")
            val address = GmailClient({ token }, { "" }).profile()
            if (!isValidRecipient(address)) throw MailProviderException(MailFailure.InvalidResponse)
            tokenMutex.withLock { tokens[address] = token to SystemClock.elapsedRealtime() }
            preferences.edit().putStringSet("accounts", accounts.map { it.id }.toSet() + address).putString("selected", address).apply()
            selected = address
            Log.d("MMail", "operation=googleSignIn state=completed")
            return address
        } catch (exception: MailProviderException) {
            val http = exception.cause as? MailHttpException
            Log.w("MMail", "operation=googleSignIn state=failed phase=$phase failure=${exception.failure} code=${(exception.cause as? ApiException)?.statusCode} http=${http?.statusCode} reason=${http?.reason} project=${http?.projectNumber}")
            if (phase == "profile" && exception.failure in setOf(MailFailure.Authentication, MailFailure.GoogleConfiguration)) {
                authorizedToken?.let { clearRejectedToken(it) }
            }
            throw exception
        }
    }
    override suspend fun selectAccount(id: String) {
        if (accounts.none { it.id == id }) throw MailProviderException(MailFailure.Authentication)
        selected = id
        preferences.edit().putString("selected", id).apply()
    }
    override suspend fun signOut() {
        clearAttachments()
        val remaining = accounts.filterNot { it.id == selected }.map { it.id }.toSet()
        tokenMutex.withLock { tokens.remove(selected) }
        selected = remaining.firstOrNull()
        preferences.edit().putStringSet("accounts", remaining).putString("selected", selected).apply()
    }
    override suspend fun photo(address: String?): ByteArray? = null
    override suspend fun loadMailbox(): MailboxState = gmail { loadMailbox() }
    override suspend fun sync(mailbox: MailboxState): MailboxState = gmail { sync(mailbox) }
    override suspend fun loadFolders(): List<AccountFolder> = gmail { loadFolders() }
    override suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState = gmail { loadFolder(mailbox, folder) }
    override suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState = gmail { loadMore(mailbox, folder) }
    override suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState =
        gmail { search(mailbox, folder, query, cursor) }
    override suspend fun searchContacts(query: String): List<Contact> {
        val account = selected ?: throw MailProviderException(MailFailure.Authentication)
        return coroutineScope {
            val contacts = async {
                contactsFrom(account, contactScopes) {
                    if (account !in preparedContacts) {
                        search("")
                        preparedContacts.add(account)
                    }
                    search(query)
                }
            }
            // Personal accounts have no directory.
            val directory = async {
                if (account.substringAfterLast('@').lowercase() in setOf("gmail.com", "googlemail.com")) emptyList()
                else contactsFrom(account, directoryScopes) { searchDirectory(query) }
            }
            contacts.await() + directory.await()
        }
    }

    /** A source that fails or was not allowed is empty, so it never hides the results of the other one. */
    private suspend fun contactsFrom(account: String, scopes: List<Scope>, search: suspend PeopleClient.() -> List<Contact>): List<Contact> {
        var token: String? = null
        return try {
            token = contactsToken(account, scopes) ?: return emptyList()
            PeopleClient(token).search()
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=googleContactSearch state=failed failure=${exception.failure} directory=${scopes == directoryScopes}")
            if (exception.failure == MailFailure.Authentication) token?.let { clearRejectedToken(it) }
            emptyList()
        }
    }
    override suspend fun loadMessage(mail: Mail): Mail = gmail { loadMessage(mail) }
    override suspend fun setRead(id: String, read: Boolean) = gmail { setRead(id, read) }
    override suspend fun setStarred(id: String, starred: Boolean) = gmail { setStarred(id, starred) }
    override suspend fun move(id: String, destination: Folder) = gmail { move(id, destination) }
    override suspend fun send(draft: Draft) =
        if (draft.source?.kind == DraftKind.Forward) sendDraft(saveDraft(null, draft), draft) else gmail { send(draft) }
    override val forwardedContent = ForwardedContent.OnSend
    override val savesDrafts = true
    override suspend fun saveDraft(id: String?, draft: Draft): String = gmail { saveDraft(id, draft) }
    override suspend fun draftId(mail: Mail): String = gmail { draftId(mail) }
    override suspend fun sendDraft(id: String, draft: Draft) =
        if (draft.source?.kind == DraftKind.Forward) sendWithAttachments(id, draft, emptyList()) else gmail { sendDraft(id, draft) }
    override suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>) =
        staged(attachments, GMAIL_MESSAGE_LIMIT) { files -> gmail { sendDraft(draftId ?: throw MailProviderException(MailFailure.Rejected), draft, files) } }
    override suspend fun deleteDraft(id: String) = gmail { deleteDraft(id) }
    suspend fun watchInbox(topicName: String): GmailWatch = gmail { watchInbox(topicName) }
    suspend fun stopWatch() = gmail { stopWatch() }

    override suspend fun listAttachments(mail: Mail): List<MailAttachment> = gmail { loadAttachments(mail) }
    override suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File) =
        gmail { downloadAttachment(mail, attachment, destination) }
}
