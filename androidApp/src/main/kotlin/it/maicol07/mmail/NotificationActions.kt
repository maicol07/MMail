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
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.Draft
import it.maicol07.mmail.data.DraftKind
import it.maicol07.mmail.data.DraftSource
import it.maicol07.mmail.data.Folder
import it.maicol07.mmail.data.MailNotifications
import it.maicol07.mmail.data.MailProviderException
import it.maicol07.mmail.data.MessageTarget
import it.maicol07.mmail.data.replySubject
import it.maicol07.mmail.data.withSignedText
import kotlinx.coroutines.delay
import java.util.UUID

/** Hands notification actions to WorkManager so they survive the receiver's short lifetime. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val target = MailNotifications.target(intent) ?: return
        val action = intent.action?.takeIf {
            it == MailNotifications.ACTION_MARK_READ ||
                it == MailNotifications.ACTION_ARCHIVE ||
                it == MailNotifications.ACTION_DELETE ||
                it == MailNotifications.ACTION_STAR ||
                it == MailNotifications.ACTION_REPLY
        } ?: return
        // WorkManager limits input data to 10 KB, so the reply text travels through private storage.
        val reply = if (action == MailNotifications.ACTION_REPLY) UUID.randomUUID().toString() else null
        if (reply != null) replies(context).edit().putString(reply, MailNotifications.replyText(intent) ?: return).apply()
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<MailActionWorker>().setConstraints(MailServices.network)
            .setInputData(workDataOf(KEY_ACTION to action, KEY_ACCOUNT to target.accountId, KEY_MESSAGE to target.messageId, KEY_REPLY to reply)).build())
    }
}

/** Runs a notification action through the same server-confirmed flow as the UI; writes are never retried. */
class MailActionWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val action = inputData.getString(KEY_ACTION)
        val target = MessageTarget(inputData.getString(KEY_ACCOUNT) ?: return Result.failure(), inputData.getString(KEY_MESSAGE) ?: return Result.failure())
        val provider = MailServices.provider(applicationContext) {}
        if (action == MailNotifications.ACTION_REPLY) return reply(provider, target)
        try {
            provider.restoreAccount()
            val account = provider.accounts.find { it.id == target.accountId } ?: return Result.failure()
            // Syncing first also prepares EAS folder IDs and sync keys for the change.
            val state = MailServices.syncAccount(applicationContext, provider, account) ?: return Result.failure()
            val changed = when (action) {
                MailNotifications.ACTION_MARK_READ -> { provider.setRead(target.messageId, true); state.setRead(target.messageId, true) }
                MailNotifications.ACTION_ARCHIVE -> { provider.move(target.messageId, Folder.Archive); state.move(target.messageId, Folder.Archive) }
                MailNotifications.ACTION_DELETE -> { provider.move(target.messageId, Folder.Trash); state.move(target.messageId, Folder.Trash) }
                MailNotifications.ACTION_STAR -> {
                    provider.setStarred(target.messageId, true)
                    if (state.messages.any { it.id == target.messageId && it.starred }) state else state.toggleStar(target.messageId)
                }
                else -> return Result.failure()
            }
            MailServices.cache(applicationContext).saveExisting(account.id, changed)
            MailServices.notifications(applicationContext).cancel(target)
            return Result.success()
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=notificationAction failure=${exception.failure}")
            return Result.failure()
        }
    }

    /** Sends an inline reply at most once and reports the outcome in the notification, keeping the text if it is not confirmed. */
    private suspend fun reply(provider: CombinedMailProvider, target: MessageTarget): Result {
        val key = inputData.getString(KEY_REPLY) ?: return Result.failure()
        val text = replies(applicationContext).getString(key, null) ?: return Result.failure()
        // WorkManager reruns interrupted work, but the first run may already have sent the reply.
        val sent = runAttemptCount == 0 && try {
            sendReply(provider, target, text)
        } catch (exception: MailProviderException) {
            Log.w("MMail", "operation=notificationReply failure=${exception.failure}")
            false
        }
        val notifications = MailServices.notifications(applicationContext)
        notifications.replyFinished(target, text, sent)
        replies(applicationContext).edit().remove(key).apply()
        if (!sent) return Result.failure()
        delay(REPLY_SENT_VISIBLE_MS)
        notifications.cancel(target)
        return Result.success()
    }

    private suspend fun sendReply(provider: CombinedMailProvider, target: MessageTarget, text: String): Boolean {
        provider.restoreAccount()
        val account = provider.accounts.find { it.id == target.accountId } ?: return false
        val state = MailServices.syncAccount(applicationContext, provider, account) ?: return false
        val mail = state.messages.find { it.id == target.messageId } ?: return false
        val reply = Draft(mail.address, mail.replySubject(), source = DraftSource(mail.id, DraftKind.Reply))
        provider.send(reply.withSignedText(applicationContext, account.id, text))
        return true
    }
}

private fun replies(context: Context) = context.applicationContext.getSharedPreferences("notification_replies", Context.MODE_PRIVATE)

private const val KEY_ACTION = "action"
private const val KEY_ACCOUNT = "account"
private const val KEY_MESSAGE = "message"
private const val KEY_REPLY = "reply"
private const val REPLY_SENT_VISIBLE_MS = 4_000L
