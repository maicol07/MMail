package it.maicol07.mmail.data

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.util.Log
import com.microsoft.identity.client.AcquireTokenParameters
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAccount
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.IPublicClientApplication
import com.microsoft.identity.client.IMultipleAccountPublicClientApplication
import com.microsoft.identity.client.Prompt
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SilentAuthenticationCallback
import com.microsoft.identity.client.exception.MsalClientException
import com.microsoft.identity.client.exception.MsalException
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Works from any context; interactive sign-in needs an Activity attached through [attachActivity]. */
class OutlookProvider(
    context: Context,
    private val clientId: String,
    private val signatureHash: String,
) : NativeAttachmentProvider(context) {
    private val context = context.applicationContext
    private var activityReference = WeakReference<Activity>(null)
    fun attachActivity(activity: Activity) { activityReference = WeakReference(activity) }
    override val kind = ProviderKind.Outlook
    private var knownAccounts: List<IAccount> = emptyList()
    override val accounts: List<MailAccount> get() = knownAccounts.map { MailAccount(it.id, it.username, kind) }
    override val activeAccount: MailAccount? get() = account?.let { MailAccount(it.id, it.username, kind) }
    private val preferences = context.getSharedPreferences("mail_accounts", Activity.MODE_PRIVATE)
    override val configured: Boolean = clientId.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) &&
        signatureHash.matches(Regex("[A-Za-z0-9+/]{27}="))
    private var application: IMultipleAccountPublicClientApplication? = null
    private var account: IAccount? = null
    private val scopes = listOf("https://graph.microsoft.com/Mail.ReadWrite", "https://graph.microsoft.com/Mail.Send", "https://graph.microsoft.com/User.Read")
    /** Consented at sign-in but requested apart, so accounts that never allowed it keep renewing their mail token. */
    private val contactScopes = listOf("https://graph.microsoft.com/People.Read")
    private val graph = GraphClient(token = { accessToken() })

    private suspend fun application(): IMultipleAccountPublicClientApplication {
        application?.let { return it }
        if (!configured) throw MailProviderException(MailFailure.Authentication)
        val file = withContext(Dispatchers.IO) {
            try {
                val redirect = Uri.Builder().scheme("msauth").authority(context.packageName).appendPath(signatureHash).build()
                File(context.cacheDir, "outlook-auth.json").apply {
                    writeText(JSONObject().put("client_id", clientId).put("redirect_uri", redirect.toString())
                        .put("account_mode", "MULTIPLE").put("authorization_user_agent", "BROWSER")
                        .put("broker_redirect_uri_registered", false)
                        .put("authorities", JSONArray().put(JSONObject().put("type", "AAD")
                            .put("audience", JSONObject().put("type", "AzureADandPersonalMicrosoftAccount").put("tenant_id", "common"))))
                        .put("logging", JSONObject().put("pii_enabled", false).put("logcat_enabled", false)).toString())
                }
            } catch (exception: IOException) {
                throw MailProviderException(MailFailure.Authentication, exception)
            }
        }
        return suspendCancellableCoroutine { continuation ->
            PublicClientApplication.createMultipleAccountPublicClientApplication(context, file,
                object : IPublicClientApplication.IMultipleAccountApplicationCreatedListener {
                    override fun onCreated(app: IMultipleAccountPublicClientApplication) {
                        application = app
                        if (continuation.isActive) continuation.resume(app)
                    }
                    override fun onError(exception: MsalException) {
                        if (continuation.isActive) continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
                    }
                })
        }
    }

    override suspend fun restoreAccount(): String? {
        if (!configured) return null
        val app = application()
        return suspendCancellableCoroutine { continuation ->
            app.getAccounts(object : IPublicClientApplication.LoadAccountsCallback {
                override fun onTaskCompleted(result: List<IAccount>) {
                    knownAccounts = result
                    val id = preferences.getString("outlook", null)
                    account = result.find { it.id == id } ?: result.firstOrNull()
                    if (continuation.isActive) continuation.resume(account?.username)
                }
                override fun onError(exception: MsalException) {
                    if (continuation.isActive) continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
                }
            })
        }
    }

    override suspend fun signIn(): String {
        Log.d("MMail", "operation=signIn state=started")
        val app = application()
        val activity = activityReference.get() ?: throw MailProviderException(MailFailure.Authentication)
        return suspendCancellableCoroutine { continuation ->
            val parameters = AcquireTokenParameters.Builder().startAuthorizationFromActivity(activity)
                .withPrompt(Prompt.SELECT_ACCOUNT)
                .withScopes(scopes).withOtherScopesToAuthorize(contactScopes).withCallback(object : AuthenticationCallback {
                    override fun onSuccess(result: IAuthenticationResult) {
                        Log.d("MMail", "operation=signIn state=completed")
                        account = result.account
                        knownAccounts = (knownAccounts.filterNot { it.id == result.account.id } + result.account)
                        preferences.edit().putString("outlook", result.account.id).apply()
                        if (continuation.isActive) continuation.resume(result.account.username)
                    }
                    override fun onError(exception: MsalException) {
                        if (continuation.isActive) continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
                    }
                    override fun onCancel() {
                        continuation.cancel(CancellationException("Sign-in cancelled"))
                    }
                }).build()
            app.acquireToken(parameters)
        }
    }

    override suspend fun signOut() {
        val app = application()
        val current = account ?: return
        clearAttachments()
        suspendCancellableCoroutine { continuation ->
            app.removeAccount(current, object : IMultipleAccountPublicClientApplication.RemoveAccountCallback {
                override fun onRemoved() {
                    knownAccounts = knownAccounts.filterNot { it.id == current.id }
                    account = knownAccounts.firstOrNull()
                    preferences.edit().putString("outlook", account?.id).apply()
                    if (continuation.isActive) continuation.resume(Unit)
                }
                override fun onError(exception: MsalException) {
                    if (continuation.isActive) continuation.resumeWithException(MailProviderException(MailFailure.Authentication, exception))
                }
            })
        }
    }

    override suspend fun selectAccount(id: String) {
        account = knownAccounts.find { it.id == id } ?: throw MailProviderException(MailFailure.Authentication)
        preferences.edit().putString("outlook", id).apply()
    }

    override suspend fun photo(address: String?): ByteArray? {
        // Capture the account before suspension so an avatar can never use another account's token.
        val current = account ?: throw MailProviderException(MailFailure.Authentication)
        return photoOf(current.id, address)
    }

    override suspend fun photoOf(accountId: String, address: String?): ByteArray? {
        val owner = knownAccounts.find { it.id == accountId } ?: throw MailProviderException(MailFailure.Authentication)
        return GraphClient(token = { accessToken(owner) }).photo(address)
    }

    private suspend fun accessToken(
        current: IAccount = account ?: throw MailProviderException(MailFailure.Authentication), scopes: List<String> = this.scopes,
    ): String {
        Log.d("MMail", "operation=accessToken state=started")
        val app = application()
        return suspendCancellableCoroutine { continuation ->
            val parameters = AcquireTokenSilentParameters.Builder().forAccount(current).fromAuthority(current.authority)
                .withScopes(scopes).withCallback(object : SilentAuthenticationCallback {
                override fun onSuccess(result: IAuthenticationResult) {
                    Log.d("MMail", "operation=accessToken state=completed")
                    if (continuation.isActive) continuation.resume(result.accessToken)
                }
                override fun onError(exception: MsalException) {
                    Log.w("MMail", "operation=accessToken error=${exception.errorCode}")
                    // An expired token cannot be renewed offline, which does not mean that the account must sign in again.
                    val offline = exception.errorCode == MsalClientException.DEVICE_NETWORK_NOT_AVAILABLE || exception.errorCode == MsalClientException.IO_ERROR
                    if (continuation.isActive) continuation.resumeWithException(MailProviderException(if (offline) MailFailure.Network else MailFailure.Authentication, exception))
                }
                }).build()
            app.acquireTokenSilentAsync(parameters)
        }
    }

    override suspend fun loadMailbox(): MailboxState {
        Log.d("MMail", "operation=loadMailbox state=started")
        try {
            return graph.loadMailbox().also { Log.d("MMail", "operation=loadMailbox state=completed") }
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=loadMailbox failure=${exception.failure} cause=${exception.cause?.javaClass?.simpleName}")
            (exception.cause as? SocketException)?.let { Log.w("MMail", "operation=loadMailbox socketError=${it.message}") }
            throw exception
        }
    }
    override suspend fun sync(mailbox: MailboxState): MailboxState = try {
        graph.sync(mailbox)
    } catch (exception: MailProviderException) {
        // Class and source line only: exception messages may quote message fields.
        val cause = exception.cause ?: exception
        Log.w("MMail", "operation=sync failure=${exception.failure} cause=${cause.javaClass.simpleName} " +
            "at=${cause.stackTrace.firstOrNull { it.className.startsWith("it.maicol07") }}")
        throw exception
    }
    override suspend fun setRead(id: String, read: Boolean) = graph.setRead(id, read)
    override suspend fun loadFolders(): List<AccountFolder> = graph.loadFolders()
    override suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState = graph.loadFolder(mailbox, folder)
    override suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState = graph.loadMore(mailbox, folder)
    override suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState =
        graph.search(mailbox, folder, query, cursor)
    override suspend fun searchContacts(query: String): List<Contact> {
        val current = account ?: throw MailProviderException(MailFailure.Authentication)
        return GraphClient(token = { accessToken(current, contactScopes) }).searchContacts(query)
    }
    override suspend fun loadMessage(mail: Mail): Mail = graph.loadMessage(mail)
    override suspend fun setStarred(id: String, starred: Boolean) = graph.setStarred(id, starred)
    override suspend fun move(id: String, destination: Folder) = graph.move(id, destination)
    override suspend fun send(draft: Draft) = graph.send(draft)
    override val savesDrafts = true
    override suspend fun saveDraft(id: String?, draft: Draft): String = graph.saveDraft(id, draft)
    override suspend fun draftId(mail: Mail): String = mail.id
    override suspend fun sendDraft(id: String, draft: Draft) = graph.sendDraft(id, draft)
    override suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>) =
        staged(attachments, GRAPH_ATTACHMENT_LIMIT) { graph.sendDraft(draftId ?: throw MailProviderException(MailFailure.Rejected), draft, it.files) }
    override suspend fun deleteDraft(id: String) = graph.deleteDraft(id)

    suspend fun createInboxSubscription(notificationUrl: String, clientState: String): GraphSubscription =
        graph.createInboxSubscription(notificationUrl, clientState)
    suspend fun renewSubscription(subscriptionId: String): GraphSubscription =
        graph.renewSubscription(subscriptionId)
    suspend fun deleteSubscription(subscriptionId: String) =
        graph.deleteSubscription(subscriptionId)

    override suspend fun listAttachments(mail: Mail): List<MailAttachment> = graph.loadAttachments(mail)
    override suspend fun cloudAttachmentUrl(mail: Mail, attachment: MailAttachment): String = graph.cloudAttachmentUrl(mail, attachment)
    override suspend fun downloadAttachment(mail: Mail, attachment: MailAttachment, destination: File) =
        graph.downloadAttachment(mail, attachment, destination)
}
