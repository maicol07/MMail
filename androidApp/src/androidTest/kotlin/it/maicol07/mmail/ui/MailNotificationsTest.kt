package it.maicol07.mmail.ui

import android.Manifest
import android.app.NotificationManager
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import it.maicol07.mmail.MailServices
import it.maicol07.mmail.data.Mail
import it.maicol07.mmail.data.NotificationOptions
import it.maicol07.mmail.data.NotificationQuickAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MailNotificationsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun newMailIsABubbleConversationWithTheSenderPicture() {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val provider = MultipleAccountsProvider()
        val account = provider.activeAccount!!
        val notifications = MailServices.notifications(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val shortcuts = context.getSystemService(ShortcutManager::class.java)
        notifications.remove(account.id)
        try {
            val mail = Mail("m1", "Alice", "alice@example.com", "Hello", "Body", receivedAt = System.currentTimeMillis())
            runBlocking { notifications.notify(provider, account, listOf(mail), archive = true, NotificationOptions(quickActions = listOf(NotificationQuickAction.Reply, NotificationQuickAction.Star, NotificationQuickAction.Delete))) }
            val conversation = "a\nalice@example.com"
            var posted = manager.activeNotifications.find { it.notification.shortcutId == conversation }
            repeat(20) {
                if (posted == null) Thread.sleep(100)
                posted = manager.activeNotifications.find { it.notification.shortcutId == conversation }
            }
            assertNotNull(posted)
            val actions = posted!!.notification.actions
            assertEquals(3, actions.size)
            assertEquals(listOf(true, false, false), actions.map { !it.remoteInputs.isNullOrEmpty() })
            assertTrue(shortcuts.dynamicShortcuts.any { it.id == conversation })
            val icon = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            posted!!.notification.bubbleMetadata!!.icon!!.loadDrawable(context)!!.apply { setBounds(0, 0, 100, 100) }.draw(Canvas(icon))
            assertEquals(Color.RED, icon.getPixel(50, 50))
            fun active() = manager.activeNotifications.filter { it.notification.group == posted!!.notification.group }
            notifications.cancelHandled(account.id) { it == "other" }
            assertTrue(active().any { it.notification.shortcutId == conversation })
            notifications.cancelHandled(account.id) { it == "m1" }
            repeat(20) { if (active().isNotEmpty()) Thread.sleep(100) }
            assertTrue(active().isEmpty())
        } finally {
            notifications.remove(account.id)
        }
        assertTrue(shortcuts.dynamicShortcuts.none { it.id.startsWith("a\n") })
    }
}
