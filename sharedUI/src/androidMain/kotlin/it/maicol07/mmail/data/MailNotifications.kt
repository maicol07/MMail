package it.maicol07.mmail.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import it.maicol07.mmail.resources.Res
import it.maicol07.mmail.resources.add_star
import it.maicol07.mmail.resources.archive_action
import it.maicol07.mmail.resources.delete_action
import it.maicol07.mmail.resources.mark_read_action
import it.maicol07.mmail.resources.message_sent
import it.maicol07.mmail.resources.new_messages
import it.maicol07.mmail.resources.realtime_service_channel
import it.maicol07.mmail.resources.realtime_service_text
import it.maicol07.mmail.resources.realtime_service_title
import it.maicol07.mmail.resources.reply
import it.maicol07.mmail.resources.reply_unconfirmed
import it.maicol07.mmail.ui.components.ProviderAvatarLoader
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

/**
 * New-mail notifications: one channel and group per account, a tag per message.
 * Each sender is a conversation (long-lived shortcut), which Android requires to offer bubbles; those open [bubbleActivity].
 * Taps open [activity]; actions are delivered to [receiver] as one of the `ACTION_*` names.
 */
class MailNotifications(
    context: Context,
    private val smallIcon: Int,
    private val activity: Class<out Activity>,
    private val bubbleActivity: Class<out Activity>,
    private val receiver: Class<out BroadcastReceiver>,
) {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)
    private val notified = this.context.getSharedPreferences("mail_notifications", Context.MODE_PRIVATE)

    /** Posts [mails] newer than anything already notified for [account]; repeated syncs never notify a message twice. [provider] must have [account] selected. */
    suspend fun notify(
        provider: AccountMailProvider,
        account: MailAccount,
        mails: List<Mail>,
        archive: Boolean,
        options: NotificationOptions = NotificationPreferencesStore.load(context),
    ) {
        val last = notified.getLong(account.id, Long.MIN_VALUE)
        val fresh = mails.filter { (it.receivedAt ?: Long.MIN_VALUE) > last }
        if (fresh.isEmpty()) return
        notified.edit().putLong(account.id, fresh.maxOf { it.receivedAt ?: Long.MIN_VALUE }).apply()
        if (!options.isAccountNotificationsEnabled(account.id)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val channel = channel(account)
        val markRead = getString(Res.string.mark_read_action)
        val archiveLabel = getString(Res.string.archive_action)
        val deleteLabel = getString(Res.string.delete_action)
        val starLabel = getString(Res.string.add_star)
        val replyLabel = getString(Res.string.reply)
        val pictures = senderPictures(provider, fresh)
        val user = Person.Builder().setName(account.address.ifBlank { "MMail" }).build()
        for (mail in fresh) {
            val target = MessageTarget(account.id, mail.id)
            val name = mail.sender.ifBlank { mail.address }.ifBlank { "?" }
            val picture = avatar(name, pictures[mail.address])
            val icon = IconCompat.createWithAdaptiveBitmap(picture)
            val sender = Person.Builder().setName(name).setKey(mail.address.lowercase().ifBlank { name }).setIcon(icon).build()
            val conversation = pushConversation(target, sender, icon)
            val text = if (options.showBodyPreview) listOf(mail.subject, mail.body).filter { it.isNotBlank() }.joinToString("\n") else mail.subject
            val builder = NotificationCompat.Builder(context, channel).setSmallIcon(smallIcon)
                .setContentTitle(name).setContentText(mail.subject)
                .setStyle(NotificationCompat.MessagingStyle(user).addMessage(text, mail.receivedAt ?: System.currentTimeMillis(), sender))
                .setShortcutId(conversation).setBubbleMetadata(bubble(target, icon))
                .setCategory(NotificationCompat.CATEGORY_EMAIL).setGroup(channel).setAutoCancel(true)
                .apply {
                    // MessagingStyle shows sender icons only since Android 9.
                    if (Build.VERSION.SDK_INT < 28) setLargeIcon(Bitmap.createBitmap(picture, AVATAR_INSET, AVATAR_INSET, AVATAR_VISIBLE, AVATAR_VISIBLE))
                    mail.receivedAt?.let { setWhen(it).setShowWhen(true) }
                }
                .setContentIntent(openIntent(target))
            if (NotificationQuickAction.MarkRead in options.quickActions) {
                builder.addAction(0, markRead, action(ACTION_MARK_READ, target))
            }
            if (NotificationQuickAction.Archive in options.quickActions && archive && mail.folder != Folder.Archive) {
                builder.addAction(0, archiveLabel, action(ACTION_ARCHIVE, target))
            }
            if (NotificationQuickAction.Delete in options.quickActions && mail.folder != Folder.Trash) {
                builder.addAction(0, deleteLabel, action(ACTION_DELETE, target))
            }
            if (NotificationQuickAction.Star in options.quickActions && !mail.starred) {
                builder.addAction(0, starLabel, action(ACTION_STAR, target))
            }
            if (NotificationQuickAction.Reply in options.quickActions && mail.address.isNotBlank()) {
                // Suggested replies would send mail with a single tap.
                builder.addAction(NotificationCompat.Action.Builder(0, replyLabel, replyIntent(target))
                    .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(replyLabel).build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setAllowGeneratedReplies(false).build())
            }
            manager.notify(tag(target), MESSAGE_ID, builder.build())
        }
        val total = manager.activeNotifications.count { it.notification.group == channel && it.id == MESSAGE_ID }
        manager.notify(account.id, SUMMARY_ID, NotificationCompat.Builder(context, channel).setSmallIcon(smallIcon)
            .setContentTitle(account.address).setContentText(getPluralString(Res.plurals.new_messages, total, total))
            .setCategory(NotificationCompat.CATEGORY_EMAIL).setGroup(channel).setGroupSummary(true).setAutoCancel(true).build())
    }

    /**
     * Replaces the message's notification with the outcome of an inline reply. Android ignores cancelling a notification
     * just replied to, so it must be updated first. An unconfirmed reply keeps its [text] visible until dismissed.
     */
    @SuppressLint("MissingPermission")
    suspend fun replyFinished(target: MessageTarget, text: String, sent: Boolean) {
        manager.notify(tag(target), MESSAGE_ID, NotificationCompat.Builder(context, channelId(target.accountId)).setSmallIcon(smallIcon)
            .setContentTitle(getString(if (sent) Res.string.message_sent else Res.string.reply_unconfirmed)).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(openIntent(target))
            .setCategory(NotificationCompat.CATEGORY_EMAIL).setGroup(channelId(target.accountId)).setSilent(sent).build())
    }

    fun cancel(target: MessageTarget) = cancelTags(target.accountId) { it.tag == tag(target) }

    /** Cancels [accountId]'s new-mail notifications whose message ID matches [handled]; reply outcomes stay until dismissed. */
    fun cancelHandled(accountId: String, handled: (String) -> Boolean) = cancelTags(accountId) {
        // Only new-mail notifications belong to a conversation shortcut.
        NotificationCompat.getShortcutId(it.notification) != null && handled(it.tag.removePrefix(tag(MessageTarget(accountId, ""))))
    }

    /** Cancellation is asynchronous, so whether the summary is still needed is decided on the initial snapshot. */
    private fun cancelTags(accountId: String, matches: (StatusBarNotification) -> Boolean) {
        val group = channelId(accountId)
        val (cancelled, kept) = manager.activeNotifications.filter { it.notification.group == group && it.id == MESSAGE_ID }.partition(matches)
        cancelled.forEach { manager.cancel(it.tag, it.id) }
        if (cancelled.isNotEmpty() && kept.isEmpty()) manager.cancel(accountId, SUMMARY_ID)
    }

    /** Removes a signed-out account's notifications, conversations, channel and notification history. */
    fun remove(accountId: String) {
        val group = channelId(accountId)
        manager.activeNotifications.filter { it.notification.group == group }.forEach { manager.cancel(it.tag, it.id) }
        ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED)
            .map { it.id }.filter { it.startsWith(conversationPrefix(accountId)) }
            .takeIf { it.isNotEmpty() }?.let { ShortcutManagerCompat.removeLongLivedShortcuts(context, it) }
        manager.deleteNotificationChannel(group)
        notified.edit().remove(accountId).apply()
    }

    /** Builds the low-priority ongoing notification used by the realtime push foreground service. */
    suspend fun realtimeServiceNotification(): android.app.Notification {
        val channelName = getString(Res.string.realtime_service_channel)
        val title = getString(Res.string.realtime_service_title)
        val text = getString(Res.string.realtime_service_text)
        manager.createNotificationChannel(
            NotificationChannel(REALTIME_CHANNEL_ID, channelName, NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            },
        )
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, activity).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, REALTIME_CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(contentIntent)
            .build()
    }

    /** Loads pictures from the sources enabled in settings; slow ones fall back to initials instead of delaying the notifications. */
    private suspend fun senderPictures(provider: AccountMailProvider, mails: List<Mail>): Map<String, Bitmap?> = coroutineScope {
        val loader = ProviderAvatarLoader(provider, provider.activeAccount?.id)
        val options = loadRenderingPreferences(context).options
        mails.map { it.address }.distinct().map { address ->
            async { address to withTimeoutOrNull(PICTURE_TIMEOUT_MS) { loader.load(address, owner = false, options)?.asAndroidBitmap() } }
        }.awaitAll().toMap()
    }

    /** Draws [picture], or the initial of [name], inside the visible area of an adaptive icon. */
    private fun avatar(name: String, picture: Bitmap?): Bitmap {
        val result = Bitmap.createBitmap(AVATAR_SIZE, AVATAR_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        if (picture != null) {
            canvas.drawColor(android.graphics.Color.WHITE)
            val scale = AVATAR_VISIBLE.toFloat() / maxOf(picture.width, picture.height)
            val halfWidth = (picture.width * scale / 2).toInt()
            val halfHeight = (picture.height * scale / 2).toInt()
            val center = AVATAR_SIZE / 2
            canvas.drawBitmap(picture, null, Rect(center - halfWidth, center - halfHeight, center + halfWidth, center + halfHeight), Paint(Paint.FILTER_BITMAP_FLAG))
            return result
        }
        val dynamic = Build.VERSION.SDK_INT >= 31
        canvas.drawColor(if (dynamic) context.getColor(android.R.color.system_accent1_100) else 0xFFEADDFF.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dynamic) context.getColor(android.R.color.system_accent1_900) else 0xFF21005D.toInt()
            textAlign = Paint.Align.CENTER
            textSize = AVATAR_VISIBLE / 2f
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText(name.take(1).uppercase(), AVATAR_SIZE / 2f, (AVATAR_SIZE - paint.ascent() - paint.descent()) / 2, paint)
        return result
    }

    /** Publishes the sender's conversation shortcut, which opens their latest notified message, and returns its ID. */
    private fun pushConversation(target: MessageTarget, sender: Person, icon: IconCompat): String {
        val id = conversationPrefix(target.accountId) + sender.key
        ShortcutManagerCompat.pushDynamicShortcut(context, ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(sender.name!!).setLongLived(true).setPerson(sender).setIcon(icon)
            .setIntent(Intent(context, activity).setAction(Intent.ACTION_VIEW).putTarget(target)).build())
        return id
    }

    private fun bubble(target: MessageTarget, icon: IconCompat): NotificationCompat.BubbleMetadata {
        // Android requires a mutable intent for bubbles; it is explicit, so it cannot be redirected.
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = PendingIntent.getActivity(context, target.hashCode(), Intent(context, bubbleActivity).setAction(Intent.ACTION_VIEW).putTarget(target),
            mutable or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.BubbleMetadata.Builder(intent, icon).setDesiredHeight(600).build()
    }

    private fun channel(account: MailAccount): String {
        val id = channelId(account.id)
        manager.createNotificationChannel(NotificationChannel(id, account.address, NotificationManager.IMPORTANCE_DEFAULT))
        return id
    }

    private fun openIntent(target: MessageTarget): PendingIntent = PendingIntent.getActivity(context, target.hashCode(), Intent(context, activity).putTarget(target)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Android writes the typed text into the intent, so it must be mutable; it is explicit, so it cannot be redirected. */
    private fun replyIntent(target: MessageTarget): PendingIntent = PendingIntent.getBroadcast(context, (ACTION_REPLY to target).hashCode(),
        Intent(context, receiver).setAction(ACTION_REPLY).putTarget(target),
        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(name: String, target: MessageTarget): PendingIntent = PendingIntent.getBroadcast(context, (name to target).hashCode(),
        Intent(context, receiver).setAction(name).putTarget(target), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        const val ACTION_MARK_READ = "it.maicol07.mmail.action.MARK_READ"
        const val ACTION_ARCHIVE = "it.maicol07.mmail.action.ARCHIVE"
        const val ACTION_DELETE = "it.maicol07.mmail.action.DELETE"
        const val ACTION_STAR = "it.maicol07.mmail.action.STAR"
        const val ACTION_REPLY = "it.maicol07.mmail.action.REPLY"
        private const val KEY_REPLY = "reply"
        private const val REALTIME_CHANNEL_ID = "mail_realtime_status"
        private const val EXTRA_ACCOUNT = "it.maicol07.mmail.extra.ACCOUNT"
        private const val EXTRA_MESSAGE = "it.maicol07.mmail.extra.MESSAGE"
        private const val MESSAGE_ID = 1
        private const val SUMMARY_ID = 0
        private const val PICTURE_TIMEOUT_MS = 5_000L
        /** Adaptive icon proportions: 108 units, of which the central 72 are visible. */
        private const val AVATAR_SIZE = 216
        private const val AVATAR_VISIBLE = 144
        private const val AVATAR_INSET = (AVATAR_SIZE - AVATAR_VISIBLE) / 2
        private fun conversationPrefix(accountId: String) = "$accountId\n"
        private fun channelId(accountId: String) = "mail:$accountId"
        fun channelIdFor(accountId: String): String = channelId(accountId)
        private fun tag(target: MessageTarget) = "${target.accountId}\n${target.messageId}"
        private fun Intent.putTarget(target: MessageTarget): Intent = putExtra(EXTRA_ACCOUNT, target.accountId).putExtra(EXTRA_MESSAGE, target.messageId)

        /** The text typed into the reply action, if any. */
        fun replyText(intent: Intent): String? =
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()?.takeIf { it.isNotBlank() }

        /** The message a notification intent refers to, if any. */
        fun target(intent: Intent?): MessageTarget? {
            val account = intent?.getStringExtra(EXTRA_ACCOUNT) ?: return null
            return MessageTarget(account, intent.getStringExtra(EXTRA_MESSAGE) ?: return null)
        }
    }
}
