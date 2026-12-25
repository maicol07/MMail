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
import it.maicol07.mmail.data.ImapProvider
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.MailNotifications
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.MailboxCache
import it.maicol07.mmail.data.MailboxState
import it.maicol07.mmail.data.NotificationPreferencesStore
import it.maicol07.mmail.data.OutlookProvider
import it.maicol07.mmail.data.ProviderRegistry
import it.maicol07.mmail.data.mailboxCache
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Mail services shared by the UI, background sync and notification actions. */
internal object MailServices {
    private const val SYNC_WORK = "mail-sync"
    @Volatile private var cache: MailboxCache? = null
    /** Keeps an older concurrent sync from cancelling notifications a newer one just posted. */
    private val syncMutex = Mutex()

    /** One database connection per process, so background writes and UI writes never contend across drivers. */
    fun cache(context: Context): MailboxCache = cache ?: synchronized(this) {
        cache ?: context.applicationContext.let { app ->
            // Every read or move, from the UI or a sync, ends in a save. Missing messages are ignored: the UI's copy may predate them.
            mailboxCache(app, "mailbox.db") { accountId, mailbox ->
                val handled = mailbox.handledIds()
                notifications(app).cancelHandled(accountId) { it in handled }
            }
        }.also { cache = it }
    }

    /**
     * Builds an independent provider set that starts at [initialAccount], or at the saved selection.
     * [saveAccount] persists the selection, which only the UI does.
     */
    fun provider(context: Context, initialAccount: String? = null, saveAccount: (String?) -> Unit): CombinedMailProvider {
        val app = context.applicationContext
        return CombinedMailProvider(
            ProviderRegistry(listOf(OutlookProvider(app, BuildConfig.OUTLOOK_CLIENT_ID, BuildConfig.OUTLOOK_SIGNATURE_HASH), GoogleProvider(app), EasProvider(app), ImapProvider(app))),
            savedAccount = { initialAccount ?: preferences(app).getString("selected", null) }, saveAccount = saveAccount,
            beforeSignOut = { PushSubscriptions.releaseSignedOut(app, this, it) },
        )
    }

    fun saveSelectedAccount(context: Context, id: String?) = preferences(context).edit().putString("selected", id).apply()

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences("mail_provider", Context.MODE_PRIVATE)

    fun notifications(context: Context) =
        MailNotifications(context, R.drawable.ic_notification_mail, MainActivity::class.java, BubbleActivity::class.java, NotificationActionReceiver::class.java)

    val network = Constraints(requiredNetworkType = NetworkType.CONNECTED)

    private fun syncConstraints(wifiOnly: Boolean): Constraints = Constraints(
        requiredNetworkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
    )

    /** Applies the current notification & sync preferences to WorkManager and [RealtimeMailService]. */
    fun applySyncConfiguration(context: Context, hasAccounts: Boolean = true, replaceExisting: Boolean = false) {
        if (!hasAccounts) {
            cancelSync(context)
            return
        }
        val options = NotificationPreferencesStore.load(context)
        val minutes = options.effectivePeriodicMinutes()
        if (minutes == null) {
            WorkManager.getInstance(context).cancelUniqueWork(SYNC_WORK)
        } else {
            val policy = if (replaceExisting) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                SYNC_WORK,
                policy,
                PeriodicWorkRequestBuilder<MailSyncWorker>(minutes, TimeUnit.MINUTES)
                    .setConstraints(syncConstraints(options.wifiOnly))
                    .build(),
            )
        }
        if (options.enabled && options.instantEnabled) {
            RealtimeMailService.start(context)
        } else {
            RealtimeMailService.stop(context)
        }
        PushSubscriptions.scheduleRelease(context)
    }

    /** Keeps an existing schedule so restarts do not postpone the next run. */
    fun scheduleSync(context: Context) {
        applySyncConfiguration(context, hasAccounts = true, replaceExisting = false)
    }

    fun cancelSync(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(SYNC_WORK)
        RealtimeMailService.stop(context)
    }

    /**
     * Applies server changes to [account]'s cached mailbox and notifies about new Inbox mail.
     * Accounts never shown in the UI have no baseline and are skipped, like those signed out meanwhile. Selects [account] on [provider].
     */
    suspend fun syncAccount(context: Context, provider: CombinedMailProvider, account: MailAccount): MailboxState? = syncMutex.withLock {
        val cache = cache(context)
        val previous = cache.load(account.id) ?: return@withLock null
        provider.selectAccount(account.id)
        val synced = provider.sync(previous)
        if (!cache.saveExisting(account.id, synced)) return@withLock null
        val options = NotificationPreferencesStore.load(context)
        val notifications = notifications(context)
        if (Folder.Inbox in synced.loadedFolders) {
            // Messages deleted or moved elsewhere disappear from the synced mailbox.
            val present = synced.messages.mapTo(HashSet()) { it.id }
            notifications.cancelHandled(account.id) { it !in present }
        }
        notifications.notify(provider, account, synced.newInboxMail(previous), Folder.Archive !in synced.unavailableFolders, options)
        // Signing out while the notifications were being posted has already removed the others.
        if (!cache.contains(account.id)) notifications.remove(account.id)
        synced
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
