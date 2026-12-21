package it.maicol07.mmail

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import it.maicol07.mmail.data.Folder
import it.maicol07.mmail.data.MailNotifications
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.MessageTarget

/** Hands notification actions to WorkManager so they survive the receiver's short lifetime. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val target = MailNotifications.target(intent) ?: return
        val action = intent.action?.takeIf {
            it == MailNotifications.ACTION_MARK_READ ||
                it == MailNotifications.ACTION_ARCHIVE ||
                it == MailNotifications.ACTION_DELETE
        } ?: return
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<MailActionWorker>().setConstraints(MailServices.network)
            .setInputData(workDataOf(KEY_ACTION to action, KEY_ACCOUNT to target.accountId, KEY_MESSAGE to target.messageId)).build())
    }
}

/** Runs a notification action through the same server-confirmed flow as the UI; writes are never retried. */
class MailActionWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val action = inputData.getString(KEY_ACTION)
        val target = MessageTarget(inputData.getString(KEY_ACCOUNT) ?: return Result.failure(), inputData.getString(KEY_MESSAGE) ?: return Result.failure())
        val provider = MailServices.provider(applicationContext) {}
        try {
            provider.restoreAccount()
            val account = provider.accounts.find { it.id == target.accountId } ?: return Result.failure()
            // Syncing first also prepares EAS folder IDs and sync keys for the change.
            val state = MailServices.syncAccount(applicationContext, provider, account) ?: return Result.failure()
            val changed = when (action) {
                MailNotifications.ACTION_MARK_READ -> { provider.setRead(target.messageId, true); state.setRead(target.messageId, true) }
                MailNotifications.ACTION_ARCHIVE -> { provider.move(target.messageId, Folder.Archive); state.move(target.messageId, Folder.Archive) }
                MailNotifications.ACTION_DELETE -> { provider.move(target.messageId, Folder.Trash); state.move(target.messageId, Folder.Trash) }
                else -> return Result.failure()
            }
            MailServices.cache(applicationContext).save(account.id, changed)
            MailServices.notifications(applicationContext).cancel(target)
            return Result.success()
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=notificationAction failure=${exception.failure}")
            return Result.failure()
        }
    }
}

private const val KEY_ACTION = "action"
private const val KEY_ACCOUNT = "account"
private const val KEY_MESSAGE = "message"
