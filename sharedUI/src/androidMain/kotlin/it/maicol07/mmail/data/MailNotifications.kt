package it.maicol07.mmail.data

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import it.maicol07.mmail.resources.Res
import it.maicol07.mmail.resources.archive_action
import it.maicol07.mmail.resources.mark_read_action
import it.maicol07.mmail.resources.new_messages
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

/**
 * New-mail notifications: one channel and group per account, a tag per message.
 * Taps open [activity]; actions are delivered to [receiver] as [ACTION_MARK_READ] or [ACTION_ARCHIVE].
 */
class MailNotifications(
    context: Context,
    private val smallIcon: Int,
    private val activity: Class<out Activity>,
    private val receiver: Class<out BroadcastReceiver>,
) {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)
    private val notified = this.context.getSharedPreferences("mail_notifications", Context.MODE_PRIVATE)

    /** Posts [mails] newer than anything already notified for [account]; repeated syncs never notify a message twice. */
    suspend fun notify(account: MailAccount, mails: List<Mail>, archive: Boolean) {
        val last = notified.getLong(account.id, Long.MIN_VALUE)
        val fresh = mails.filter { (it.receivedAt ?: Long.MIN_VALUE) > last }
        if (fresh.isEmpty()) return
        notified.edit().putLong(account.id, fresh.maxOf { it.receivedAt ?: Long.MIN_VALUE }).apply()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val channel = channel(account)
        val markRead = getString(Res.string.mark_read_action)
        val archiveLabel = getString(Res.string.archive_action)
        for (mail in fresh) {
            val target = MessageTarget(account.id, mail.id)
            val builder = NotificationCompat.Builder(context, channel).setSmallIcon(smallIcon)
                .setContentTitle(mail.sender.ifBlank { mail.address }).setContentText(mail.subject)
                .setStyle(NotificationCompat.BigTextStyle().bigText(listOf(mail.subject, mail.body).filter { it.isNotBlank() }.joinToString("\n")))
                .setCategory(NotificationCompat.CATEGORY_EMAIL).setGroup(channel).setAutoCancel(true)
                .apply { mail.receivedAt?.let { setWhen(it).setShowWhen(true) } }
                .setContentIntent(PendingIntent.getActivity(context, target.hashCode(), Intent(context, activity).putTarget(target)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(0, markRead, action(ACTION_MARK_READ, target))
            if (archive && mail.folder != Folder.Archive) builder.addAction(0, archiveLabel, action(ACTION_ARCHIVE, target))
            manager.notify(tag(target), MESSAGE_ID, builder.build())
        }
        val total = manager.activeNotifications.count { it.notification.group == channel && it.id == MESSAGE_ID }
        manager.notify(account.id, SUMMARY_ID, NotificationCompat.Builder(context, channel).setSmallIcon(smallIcon)
            .setContentTitle(account.address).setContentText(getPluralString(Res.plurals.new_messages, total, total))
            .setCategory(NotificationCompat.CATEGORY_EMAIL).setGroup(channel).setGroupSummary(true).setAutoCancel(true).build())
    }

    fun cancel(target: MessageTarget) {
        manager.cancel(tag(target), MESSAGE_ID)
        val group = channelId(target.accountId)
        if (manager.activeNotifications.none { it.notification.group == group && it.id == MESSAGE_ID }) manager.cancel(target.accountId, SUMMARY_ID)
    }

    /** Removes a signed-out account's notifications, channel and notification history. */
    fun remove(accountId: String) {
        val group = channelId(accountId)
        manager.activeNotifications.filter { it.notification.group == group }.forEach { manager.cancel(it.tag, it.id) }
        manager.deleteNotificationChannel(group)
        notified.edit().remove(accountId).apply()
    }

    private fun channel(account: MailAccount): String {
        val id = channelId(account.id)
        manager.createNotificationChannel(NotificationChannel(id, account.address, NotificationManager.IMPORTANCE_DEFAULT))
        return id
    }

    private fun action(name: String, target: MessageTarget): PendingIntent = PendingIntent.getBroadcast(context, (name to target).hashCode(),
        Intent(context, receiver).setAction(name).putTarget(target), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        const val ACTION_MARK_READ = "it.maicol07.mmail.action.MARK_READ"
        const val ACTION_ARCHIVE = "it.maicol07.mmail.action.ARCHIVE"
        private const val EXTRA_ACCOUNT = "it.maicol07.mmail.extra.ACCOUNT"
        private const val EXTRA_MESSAGE = "it.maicol07.mmail.extra.MESSAGE"
        private const val MESSAGE_ID = 1
        private const val SUMMARY_ID = 0
        private fun channelId(accountId: String) = "mail:$accountId"
        private fun tag(target: MessageTarget) = "${target.accountId}\n${target.messageId}"
        private fun Intent.putTarget(target: MessageTarget): Intent = putExtra(EXTRA_ACCOUNT, target.accountId).putExtra(EXTRA_MESSAGE, target.messageId)

        /** The message a notification intent refers to, if any. */
        fun target(intent: Intent?): MessageTarget? {
            val account = intent?.getStringExtra(EXTRA_ACCOUNT) ?: return null
            return MessageTarget(account, intent.getStringExtra(EXTRA_MESSAGE) ?: return null)
        }
    }
}
