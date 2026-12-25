package it.maicol07.mmail.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.intl.LocaleList
import it.maicol07.mmail.data.*
import it.maicol07.mmail.ui.theme.AppTheme
import it.maicol07.mmail.ui.views.settings.NotificationSettingsContent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class NotificationSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val originalLocale = java.util.Locale.getDefault()
    private var saved = NotificationOptions()
    private var changes = 0
    private var ignoringBattery = false
    private var openedChannel: MailAccount? = null
    private val actions = object : PlatformNotificationActions {
        override fun openAccountChannelSettings(account: MailAccount) { openedChannel = account }
        override fun isIgnoringBatteryOptimizations() = ignoringBattery
        override fun requestIgnoreBatteryOptimizations() { ignoringBattery = true }
    }

    // Compose Resources also reads Locale.current, so a non-English device would otherwise override the test locale.
    @Before fun useEnglish() = java.util.Locale.setDefault(java.util.Locale.ENGLISH)

    @After fun restoreLocale() = java.util.Locale.setDefault(originalLocale)

    private fun show(options: NotificationOptions) {
        saved = options
        val preferences = NotificationPreferences(options) { saved = it }
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                AppTheme(false) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        NotificationSettingsContent(preferences, actions, listOf(MailAccount("a", "a@example.com", ProviderKind.Outlook))) { changes++ }
                    }
                }
            }
        }
    }

    private fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun turningNotificationsOffHidesWhatDependsOnThem() {
        show(NotificationOptions(instantEnabled = true, syncInterval = SyncInterval.Instant))
        val dependent = listOf("Realtime push notifications", "Message preview", "Quick actions", "Relay server URL (HTTPS)", "Per-account notifications", "Realtime push unavailable")
        dependent.forEach { compose.onNodeWithText(it, substring = true).assertExists() }
        click("Enable notifications")
        dependent.forEach { compose.onNodeWithText(it, substring = true).assertDoesNotExist() }
        listOf("Synchronization", "Wi-Fi only", "Background execution").forEach { compose.onNodeWithText(it).assertExists() }
        compose.runOnIdle { assertEquals(false to 1, saved.enabled to changes) }
    }

    @Test
    fun intervalAndRealtimePushFollowEachOther() {
        show(NotificationOptions())
        click("Instant (with 15 min fallback)")
        compose.runOnIdle { assertEquals(SyncInterval.Instant to true, saved.syncInterval to saved.instantEnabled) }
        click("Realtime push notifications")
        compose.runOnIdle { assertEquals(SyncInterval.Minutes15 to false, saved.syncInterval to saved.instantEnabled) }
        click("Realtime push notifications")
        click("Every hour")
        compose.runOnIdle { assertEquals(SyncInterval.Minutes60 to false, saved.syncInterval to saved.instantEnabled) }
        click("Wi-Fi only")
        click("Message preview")
        compose.runOnIdle { assertEquals(true to false, saved.wifiOnly to saved.showBodyPreview) }
    }

    @Test
    fun relaySettingsAreTrimmedAndSavedOnlyOnRequest() {
        show(NotificationOptions(instantEnabled = true, syncInterval = SyncInterval.Instant))
        val save = compose.onNodeWithText("Save relay settings")
        save.performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Relay server URL (HTTPS)").performScrollTo().performTextInput(" https://relay.example.com ")
        compose.onNodeWithText("Relay access token (optional)").performScrollTo().performTextInput("test-token")
        compose.onNodeWithText("Gmail Pub/Sub topic").performScrollTo().performTextInput("projects/demo/topics/mmail")
        compose.runOnIdle { assertEquals(0, changes) }
        save.performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(Triple("https://relay.example.com", "test-token", "projects/demo/topics/mmail"), Triple(saved.relayUrl, saved.relayToken, saved.gmailPubSubTopic))
        }
        save.assertIsNotEnabled()
    }

    @Test
    fun quickActionsAreLimitedAndReordered() {
        show(NotificationOptions())
        click("Add star")
        compose.onNodeWithText("Reply").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Move Add star up").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(NotificationQuickAction.MarkRead, NotificationQuickAction.Star, NotificationQuickAction.Archive), saved.quickActions)
        }
    }

    @Test
    fun accountAndSystemRowsReachThePlatform() {
        show(NotificationOptions(instantEnabled = true, syncInterval = SyncInterval.Instant))
        click("Instant push")
        compose.runOnIdle { assertEquals(AccountNotificationOptions(instantEnabled = false), saved.forAccount("a")) }
        click("Sound & vibration")
        compose.runOnIdle { assertEquals("a", openedChannel?.id) }
        click("a@example.com")
        compose.onNodeWithText("Sound & vibration").assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, saved.forAccount("a").enabled) }
        click("Background execution")
        compose.onNodeWithText("Unrestricted background activity is enabled.").assertExists()
    }
}
