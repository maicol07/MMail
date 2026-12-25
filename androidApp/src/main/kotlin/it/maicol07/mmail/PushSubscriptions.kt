package it.maicol07.mmail

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.GoogleProvider
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.NotificationOptions
import it.maicol07.mmail.data.NotificationPreferencesStore
import it.maicol07.mmail.data.OutlookProvider
import it.maicol07.mmail.data.ProviderKind
import it.maicol07.mmail.data.RelayAccounts
import it.maicol07.mmail.data.httpStatus
import it.maicol07.mmail.data.relayWebSocketUrl
import it.maicol07.mmail.data.relayWebhookUrl
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Graph subscriptions and Gmail watches that notify the relay, one per account, remembered so they can be renewed and removed. */
internal object PushSubscriptions {
    private const val RELEASE_WORK = "push-release"
    private const val RENEW_THRESHOLD_MS = 12 * 60 * 60 * 1000L
    private val SIGN_OUT_TIMEOUT = 10.seconds
    private val mutex = Mutex()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("push_subscriptions", Context.MODE_PRIVATE)

    /** Creates or renews the subscriptions of [accounts]; one that fails is left out. */
    suspend fun ensure(context: Context, provider: CombinedMailProvider, accounts: List<MailAccount>, options: NotificationOptions): RelayAccounts = mutex.withLock {
        val prefs = prefs(context)
        val subscriptions = mutableMapOf<String, MailAccount>()
        val gmailAddresses = mutableMapOf<String, MailAccount>()
        for (account in accounts) {
            // Once requested, a subscription must be remembered even if the service stops, or it could not be removed.
            withContext(NonCancellable) {
                try {
                    when (account.provider) {
                        ProviderKind.Outlook -> ensureGraph(prefs, provider, account, options)?.let { subscriptions[it] = account }
                        ProviderKind.Google -> if (ensureGmail(prefs, provider, account, options)) gmailAddresses[account.address.lowercase()] = account
                        ProviderKind.ExchangeActiveSync, ProviderKind.Imap -> Unit
                    }
                } catch (exception: MailProviderException) {
                    Log.w("MMail", "operation=pushSubscribe provider=${account.provider} failure=${exception.failure}")
                }
                scheduleRelease(context)
            }
        }
        RelayAccounts(subscriptions, gmailAddresses)
    }

    private suspend fun ensureGraph(prefs: SharedPreferences, provider: CombinedMailProvider, account: MailAccount, options: NotificationOptions): String? {
        val webhookUrl = relayWebhookUrl(options.relayUrl, "webhooks/graph") ?: return null
        val outlook = provider.registry.provider(ProviderKind.Outlook) as? OutlookProvider ?: return null
        outlook.selectAccount(account.id.substringAfter(':'))
        val savedId = prefs.getString("graph_id:${account.id}", null)
        // A subscription keeps notifying the relay it was created for, so replace it when the relay changes.
        val existingId = savedId?.takeIf { prefs.getString("graph_url:${account.id}", null) == webhookUrl }
        if (savedId != null && existingId == null) {
            try {
                outlook.deleteSubscription(savedId)
            } catch (exception: MailProviderException) {
                Log.w("MMail", "operation=graphUnsubscribe failure=${exception.failure}")
            }
        }
        if (existingId != null && prefs.getLong("graph_exp:${account.id}", 0L) - System.currentTimeMillis() > RENEW_THRESHOLD_MS) return existingId
        val renewed = existingId?.let {
            try { outlook.renewSubscription(it) } catch (_: MailProviderException) { null }
        }
        val subscription = renewed ?: outlook.createInboxSubscription(webhookUrl, UUID.randomUUID().toString())
        prefs.edit()
            .putString("graph_id:${account.id}", subscription.id)
            .putLong("graph_exp:${account.id}", subscription.expirationEpochMs)
            .putString("graph_url:${account.id}", webhookUrl)
            .apply()
        return subscription.id
    }

    private suspend fun ensureGmail(prefs: SharedPreferences, provider: CombinedMailProvider, account: MailAccount, options: NotificationOptions): Boolean {
        val topic = options.gmailPubSubTopic.trim()
        if (topic.isEmpty()) return false
        val google = provider.registry.provider(ProviderKind.Google) as? GoogleProvider ?: return false
        google.selectAccount(account.id.substringAfter(':'))
        val existingExpiry = prefs.getLong("gmail_exp:${account.id}", 0L)
        val topicChanged = prefs.getString("gmail_topic:${account.id}", null) != topic
        if (topicChanged || existingExpiry - System.currentTimeMillis() <= RENEW_THRESHOLD_MS) {
            // Gmail allows one watched topic at a time.
            if (topicChanged && existingExpiry > 0L) google.stopWatch()
            val watch = google.watchInbox(topic)
            prefs.edit()
                .putLong("gmail_exp:${account.id}", watch.expirationEpochMs)
                .putString("gmail_topic:${account.id}", topic)
                .apply()
        }
        return true
    }

    /** Removes the subscription of [account], selected on [provider]; signing out goes on without a server that does not answer. */
    suspend fun releaseSignedOut(context: Context, provider: CombinedMailProvider, account: MailAccount) {
        val prefs = prefs(context)
        if (account.id !in savedAccounts(prefs)) return
        try {
            // Requests block until they end, so the removal runs on its own and only the wait for it is limited.
            val removal = CoroutineScope(Dispatchers.IO).async { mutex.withLock { release(prefs, provider, account.id) } }
            withTimeoutOrNull(SIGN_OUT_TIMEOUT) { removal.await() }
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=pushUnsubscribe provider=${account.provider} failure=${exception.failure}")
        }
        // Without the account's credentials it cannot be removed later: it expires by itself within a week.
        forget(prefs, account.id)
    }

    /** Queues the removal of subscriptions that the current settings no longer use. */
    fun scheduleRelease(context: Context) {
        if (unwanted(context).isEmpty()) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            RELEASE_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<PushReleaseWorker>().setConstraints(MailServices.network).build(),
        )
    }

    /** Returns false when some subscriptions are still to be removed. */
    suspend fun releaseUnwanted(context: Context): Boolean {
        val provider = MailServices.provider(context) {}
        provider.restoreAccount()
        val prefs = prefs(context)
        var completed = true
        for (id in unwanted(context)) mutex.withLock {
            // Push may have been turned on again while waiting.
            if (id !in unwanted(context)) return@withLock
            if (provider.accounts.none { it.id == id }) {
                if (provider.restoreFailure == null) forget(prefs, id) else completed = false
                return@withLock
            }
            try {
                provider.useAccount(id)
                release(prefs, provider, id)
            } catch (exception: MailProviderException) {
                Log.w("MMail", "operation=pushUnsubscribe failure=${exception.failure}")
                completed = false
            }
        }
        return completed
    }

    private suspend fun release(prefs: SharedPreferences, provider: CombinedMailProvider, accountId: String) {
        val now = System.currentTimeMillis()
        val graphId = prefs.getString("graph_id:$accountId", null)
        try {
            if (graphId != null && prefs.getLong("graph_exp:$accountId", 0L) > now) {
                (provider.registry.provider(ProviderKind.Outlook) as? OutlookProvider)?.deleteSubscription(graphId)
            }
            if (prefs.getLong("gmail_exp:$accountId", 0L) > now) {
                (provider.registry.provider(ProviderKind.Google) as? GoogleProvider)?.stopWatch()
            }
        } catch (exception: MailProviderException) {
            // The server no longer has it.
            if (exception.httpStatus != 404) throw exception
        }
        forget(prefs, accountId)
    }

    private fun unwanted(context: Context): Set<String> {
        val options = NotificationPreferencesStore.load(context)
        val prefs = prefs(context)
        return savedAccounts(prefs).filterTo(mutableSetOf()) { id ->
            !options.isAccountInstantEnabled(id) || relayWebSocketUrl(options.relayUrl) == null ||
                prefs.contains("gmail_exp:$id") && options.gmailPubSubTopic.isBlank()
        }
    }

    private fun savedAccounts(prefs: SharedPreferences): Set<String> =
        prefs.all.keys.filter { it.startsWith("graph_id:") || it.startsWith("gmail_exp:") }.mapTo(mutableSetOf()) { it.substringAfter(':') }

    private fun forget(prefs: SharedPreferences, accountId: String) =
        prefs.edit().apply { listOf("graph_id", "graph_exp", "graph_url", "gmail_exp", "gmail_topic").forEach { remove("$it:$accountId") } }.apply()
}

/** Removes unused subscriptions; repeating a removal is harmless. What is left is tried again when the app starts. */
class PushReleaseWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = when {
        PushSubscriptions.releaseUnwanted(applicationContext) -> Result.success()
        runAttemptCount < 4 -> Result.retry()
        else -> Result.failure()
    }
}
