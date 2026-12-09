package it.maicol07.mmail

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.EasProvider
import it.maicol07.mmail.data.Folder
import it.maicol07.mmail.data.GoogleProvider
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.MailNotifications
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.MailboxCache
import it.maicol07.mmail.data.MailboxState
import it.maicol07.mmail.data.OutlookProvider
import it.maicol07.mmail.data.ProviderRegistry
import it.maicol07.mmail.data.mailboxCache
import java.util.concurrent.TimeUnit

/** Mail services shared by the UI, background sync and notification actions. */
internal object MailServices {
    private const val SYNC_WORK = "mail-sync"
    @Volatile private var cache: MailboxCache? = null

    /** One database connection per process, so background writes and UI writes never contend across drivers. */
    fun cache(context: Context): MailboxCache = cache ?: synchronized(this) {
        cache ?: mailboxCache(context.applicationContext, "mailbox.db").also { cache = it }
    }

    /** Builds an independent provider set; [saveAccount] persists the selection, which only the UI does. */
    fun provider(context: Context, saveAccount: (String?) -> Unit): CombinedMailProvider {
        val app = context.applicationContext
        return CombinedMailProvider(
            ProviderRegistry(listOf(OutlookProvider(app, BuildConfig.OUTLOOK_CLIENT_ID, BuildConfig.OUTLOOK_SIGNATURE_HASH), GoogleProvider(app), EasProvider(app))),
            savedAccount = { preferences(app).getString("selected", null) }, saveAccount = saveAccount,
        )
    }

    fun saveSelectedAccount(context: Context, id: String?) = preferences(context).edit().putString("selected", id).apply()

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences("mail_provider", Context.MODE_PRIVATE)

    fun notifications(context: Context) =
        MailNotifications(context, R.drawable.ic_notification_mail, MainActivity::class.java, NotificationActionReceiver::class.java)

    val network = Constraints(requiredNetworkType = NetworkType.CONNECTED)

    /** Keeps an existing schedule so restarts do not postpone the next run. */
    fun scheduleSync(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(SYNC_WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<MailSyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).build())
    }

    fun cancelSync(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(SYNC_WORK) }

    /**
     * Applies server changes to [account]'s cached mailbox and notifies about new Inbox mail.
     * Accounts never shown in the UI have no baseline and are skipped. Selects [account] on [provider].
     */
    suspend fun syncAccount(context: Context, provider: CombinedMailProvider, account: MailAccount): MailboxState? {
        val cache = cache(context)
        val previous = cache.load(account.id) ?: return null
        provider.selectAccount(account.id)
        val synced = provider.sync(previous)
        cache.save(account.id, synced)
        notifications(context).notify(account, synced.newInboxMail(previous), Folder.Archive !in synced.unavailableFolders)
        return synced
    }
}

/**
 * Periodic background sync of every signed-in account. Runs on its own provider instances, so it never changes the
 * UI's selected account. Writes to an account the UI also has open are idempotent: the next sync reapplies changes.
 */
class MailSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val provider = MailServices.provider(applicationContext) {}
        try { provider.restoreAccount() } catch (exception: MailProviderException) { Log.w("MMail", "operation=backgroundRestore failure=${exception.failure}") }
        for (account in provider.accounts) {
            try {
                MailServices.syncAccount(applicationContext, provider, account)
            } catch (exception: MailProviderException) {
                // One account's failure (e.g. Google consent needing an Activity) must not stop the others.
                Log.w("MMail", "operation=backgroundSync provider=${account.provider} failure=${exception.failure}")
            }
        }
        return Result.success()
    }
}
