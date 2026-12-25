package it.maicol07.mmail.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import it.maicol07.mmail.App
import it.maicol07.mmail.data.*
import it.maicol07.mmail.ui.views.onboarding.*
import it.maicol07.mmail.ui.views.mailbox.MailboxUiState
import it.maicol07.mmail.ui.theme.AppTheme
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AccountsUiTest {
    @get:Rule val compose = createComposeRule()
    private val originalLocale = java.util.Locale.getDefault()

    // Compose Resources also reads Locale.current, so a non-English device would otherwise override the test locale.
    @Before fun useEnglish() = java.util.Locale.setDefault(java.util.Locale.ENGLISH)

    @After fun restoreLocale() = java.util.Locale.setDefault(originalLocale)

    @Test
    fun selectsGoogleAndRequiresValidEasFields() {
        var selected: ProviderKind? = null
        var credentials: EasCredentials? = null
        val registry = ProviderRegistry(listOf(MultipleAccountsProvider(kind = ProviderKind.Google), MultipleAccountsProvider(kind = ProviderKind.ExchangeActiveSync)))
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                AppTheme(false) {
                    var details by remember { mutableStateOf(false) }
                    if (details) EasAccountScreen(registry.provider(ProviderKind.ExchangeActiveSync), MailboxUiState(), {}, {}) { credentials = it as? EasCredentials }
                    else ChooseProviderScreen(registry, MailboxUiState(), {}, {}) { selected = it; details = it == ProviderKind.ExchangeActiveSync }
                }
            }
        }
        compose.onNodeWithText("Google", substring = false).performClick()
        compose.runOnIdle { assertTrue(selected == ProviderKind.Google && credentials == null) }
        compose.onNodeWithText("Exchange ActiveSync", substring = false).performClick()
        compose.onNodeWithText("Connect", substring = false).assertIsNotEnabled()
        compose.onNodeWithText("Server URL (HTTPS)").performScrollTo().performTextInput("http://exchange.example.com")
        compose.onNodeWithText("Email address", substring = false).performScrollTo().performTextInput("user@example.com")
        compose.onNodeWithText("Username", substring = false).performScrollTo().performTextInput("DOMAIN\\user")
        compose.onNodeWithText("Password", substring = false).performScrollTo().performTextInput("test-password")
        compose.onNodeWithText("Connect", substring = false).assertIsNotEnabled()
        compose.onNodeWithText("Server URL (HTTPS)").performScrollTo().performTextReplacement("https://exchange.example.com")
        compose.onNodeWithText("Connect", substring = false).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertTrue(selected == ProviderKind.ExchangeActiveSync)
            assertTrue(credentials?.username == "DOMAIN\\user" && credentials?.address == "user@example.com")
        }
    }

    @Test
    fun imapPortsFollowTheEncryption() {
        var credentials: ImapCredentials? = null
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                AppTheme(false) {
                    ImapAccountScreen(MailboxUiState(), {}, {}) { credentials = it as? ImapCredentials }
                }
            }
        }
        compose.onNodeWithText("Email address", substring = false).performScrollTo().performTextInput("user@example.com")
        compose.onNodeWithText("Username", substring = false).performScrollTo().performTextInput("user")
        compose.onNodeWithText("Password", substring = false).performScrollTo().performTextInput("test-password")
        compose.onNodeWithText("IMAP server", substring = false).performScrollTo().performTextInput("imap.example.com")
        compose.onNodeWithText("Connect", substring = false).assertIsNotEnabled()
        compose.onNodeWithText("SMTP server", substring = false).performScrollTo().performTextInput("smtp.example.com")
        compose.onAllNodesWithText("STARTTLS")[1].performScrollTo().performClick()
        compose.onNodeWithText("Connect", substring = false).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertTrue(credentials?.imap == MailServer("imap.example.com", 993, MailSecurity.Tls))
            assertTrue(credentials?.smtp == MailServer("smtp.example.com", 587, MailSecurity.StartTls))
        }
    }

    @Test
    fun findsTheEasServerOnlyAfterConfirmingAnotherHost() {
        val redirect = EasDiscovery.Redirect("https://hosting.example.net/autodiscover.xml", "hosting.example.net", "user@example.com")
        val base = MultipleAccountsProvider(kind = ProviderKind.ExchangeActiveSync)
        val provider = object : AccountMailProvider by base {
            override suspend fun discoverServer(credentials: EasCredentials, confirmed: EasDiscovery.Redirect?): EasDiscovery =
                if (confirmed == redirect) EasDiscovery.Found("https://mail.example.com/eas") else redirect
        }
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                AppTheme(false) { EasAccountScreen(provider, MailboxUiState(), {}, {}) {} }
            }
        }
        compose.onNodeWithText("Find server automatically").assertIsNotEnabled()
        compose.onNodeWithText("Email address", substring = false).performScrollTo().performTextInput("user@example.com")
        compose.onNodeWithText("Username", substring = false).performScrollTo().performTextInput("DOMAIN\\user")
        compose.onNodeWithText("Password", substring = false).performScrollTo().performTextInput("test-password")
        compose.onNodeWithText("Find server automatically").performScrollTo().performClick()
        compose.onNodeWithText("hosting.example.net", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Connect", substring = false).assertIsNotEnabled()
        compose.onNodeWithText("Continue", substring = false).performClick()
        compose.onNodeWithText("https://mail.example.com/eas").assertExists()
        compose.onNodeWithText("Connect", substring = false).assertIsEnabled()
    }

    @Test
    fun addsAnAccountThroughFullScreensAndReturnsToTheMailbox() {
        var attempts = 0
        val base = MultipleAccountsProvider(kind = ProviderKind.Imap)
        base.accounts = emptyList()
        base.activeAccount = null
        val provider = object : AccountMailProvider by base {
            override suspend fun signIn(kind: ProviderKind, credentials: AccountCredentials?): String {
                if (attempts++ == 0) throw MailProviderException(MailFailure.Authentication)
                base.accounts = listOf(MailAccount("a", "a@example.com", kind))
                base.activeAccount = base.accounts.single()
                return "a@example.com"
            }
        }
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                Box(Modifier.requiredSize(400.dp, 800.dp)) { App(provider, mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null), RenderingPreferences(RenderingOptions()) {}) }
            }
        }
        compose.onNodeWithText("Get started").performScrollTo().performClick()
        compose.onNodeWithText("IMAP / SMTP").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("IMAP / SMTP").performScrollTo().performClick()
        for ((label, value) in listOf("Email address" to "a@example.com", "Username" to "a", "Password" to "test-password",
            "IMAP server" to "imap.example.com", "SMTP server" to "smtp.example.com")) compose.onNodeWithText(label).performScrollTo().performTextInput(value)
        // A failed sign-in keeps the form and stays in the flow while signed out.
        compose.onNodeWithText("Connect").performClick()
        compose.onNodeWithText("smtp.example.com").assertExists()
        compose.onNodeWithText("Connect").assertIsEnabled().performClick()
        compose.onNodeWithText("Message a").assertIsDisplayed()
        compose.onNodeWithText("Connect").assertDoesNotExist()
    }

    @Test
    fun switchesMailboxesAndKeepsDraftsWithTheirAccount() {
        val provider = MultipleAccountsProvider()
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                Box(Modifier.requiredSize(400.dp, 800.dp)) { App(provider, mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null), RenderingPreferences(RenderingOptions()) {}) }
            }
        }
        compose.onNodeWithText("Message a").assertIsDisplayed()
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Recipient").performTextInput("draft@example.com")
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithTag("toolbar-account-switcher").assertIsDisplayed().performClick()
        compose.onNodeWithText("Sign out").assertDoesNotExist()
        compose.onAllNodesWithText("a@example.com").assertCountEquals(1)
        compose.onNodeWithText("a@example.com").assertIsSelected()
        compose.onNodeWithContentDescription("Switch to b@example.com").performClick()
        compose.onNodeWithText("Message b").assertIsDisplayed()
        compose.onNodeWithText("Message a").assertDoesNotExist()
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        compose.onNodeWithText("draft@example.com").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithTag("toolbar-account-switcher").performClick()
        // The active account changes in place, without reordering the list.
        val activeTop = compose.onNodeWithText("b@example.com").assertIsSelected().fetchSemanticsNode().boundsInRoot.top
        val otherTop = compose.onNodeWithContentDescription("Switch to a@example.com").fetchSemanticsNode().boundsInRoot.top
        assertTrue(otherTop < activeTop)
        compose.onNodeWithContentDescription("Switch to a@example.com").performClick()
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        compose.onNodeWithText("draft@example.com").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithContentDescription("Open folders").performClick()
        compose.onNodeWithText("Junk email").assertExists()
        compose.onNodeWithText("Projects").assertDoesNotExist()
        compose.onNodeWithText("Sign out").assertDoesNotExist()
        compose.onNodeWithText("Other folders").performScrollTo().performClick()
        compose.onNodeWithText("Projects").assertExists()
        compose.onNodeWithText("Other folders").performScrollTo().performClick()
        compose.onNodeWithText("Projects").assertDoesNotExist()
        compose.onNodeWithText("Other folders").performClick()
        compose.onNodeWithText("Projects").performScrollTo().performClick()
        compose.onNodeWithText("Project message a").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open folders").performClick()
        compose.onNode(hasText("Projects") and hasClickAction()).assertIsDisplayed()
        compose.runOnIdle { assertTrue(provider.photos > 0) }
    }

    @Test
    fun swipingTheAccountButtonFollowsTheFingerAndSwitchesOnRelease() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                Box(Modifier.requiredSize(400.dp, 800.dp)) {
                    App(MultipleAccountsProvider(), mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null), RenderingPreferences(RenderingOptions()) {})
                }
            }
        }
        val button = compose.onNodeWithTag("toolbar-account-switcher")
        // A busy mailbox does not switch.
        val awaitIdle = { compose.waitUntil(10_000) { compose.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty() } }
        val awaitMessage = { subject: String -> compose.waitUntil(10_000) { compose.onNodeWithText(subject).isDisplayed() } }
        awaitIdle()
        // A drag taken slowly back to the start changes nothing.
        button.performTouchInput { down(center); repeat(4) { moveBy(Offset(0f, 10.dp.toPx())) }; repeat(4) { moveBy(Offset(0f, -10.dp.toPx()), delayMillis = 200) }; up() }
        compose.waitForIdle()
        awaitIdle()
        button.assertContentDescriptionEquals("Account: a@example.com")
        button.performTouchInput { down(center); repeat(6) { moveBy(Offset(0f, 10.dp.toPx())) } }
        compose.onNodeWithText("Message a").assertIsDisplayed()
        button.performTouchInput { up() }
        awaitMessage("Message b")
        awaitIdle()
        button.performTouchInput { swipeUp(startY = centerY, endY = centerY - 60.dp.toPx()) }
        awaitMessage("Message a")
    }

    @Test
    fun switchingFromTheSheetClosesItAndThenSlidesTheAvatar() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                Box(Modifier.requiredSize(400.dp, 800.dp)) {
                    App(MultipleAccountsProvider(), mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null), RenderingPreferences(RenderingOptions()) {})
                }
            }
        }
        val button = compose.onNodeWithTag("toolbar-account-switcher")
        button.performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Switch to b@example.com").performClick()
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        compose.onNode(isDialog()).assertExists()
        compose.onNodeWithText("Message b").assertDoesNotExist()
        var waited = 0
        while (compose.onAllNodesWithText("Message b").fetchSemanticsNodes().isEmpty() && waited++ < 60) compose.mainClock.advanceTimeByFrame()
        val frames = List(40) {
            compose.mainClock.advanceTimeByFrame()
            button.captureToImage().toPixelMap().let { image -> List(image.height) { y -> image[image.width / 2, y] } }
        }
        // Without the slide only the picture that replaces the initial would change.
        assertTrue(frames.distinct().size > 3)
    }

    @Test
    fun showsEveryAccountTogetherWithTheirNames() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                Box(Modifier.requiredSize(400.dp, 800.dp)) {
                    App(MultipleAccountsProvider(), mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null), RenderingPreferences(RenderingOptions()) {})
                }
            }
        }
        compose.onNodeWithTag("toolbar-account-switcher").performClick()
        compose.onNodeWithContentDescription("Switch to All accounts").performClick()
        compose.onNodeWithText("Message a", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Message b", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("b@example.com", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        compose.onNode(hasText("a@example.com") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(hasText("b@example.com") and hasClickAction() and hasAnyAncestor(isPopup())).performClick()
        compose.onNode(hasText("b@example.com") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }
}

internal class MultipleAccountsProvider(private val delegate: TestMailProvider = TestMailProvider(), override val kind: ProviderKind = ProviderKind.Outlook) :
    AccountMailProvider, MailProvider by delegate {
    override var accounts = listOf(MailAccount("a", "a@example.com", kind), MailAccount("b", "b@example.com", kind))
    override var activeAccount: MailAccount? = accounts.first()
    var photos = 0
    override suspend fun restoreAccount(): String? = activeAccount?.address
    override suspend fun signIn(): String = activeAccount!!.address
    override suspend fun signOut() {
        accounts = accounts.filterNot { it.id == activeAccount?.id }
        activeAccount = accounts.firstOrNull()
    }
    override suspend fun selectAccount(id: String) { activeAccount = accounts.single { it.id == id } }
    private fun loadMailbox() = MailboxState(
        messages = listOf(delegate.message.copy(subject = "Message ${activeAccount!!.id}", unread = false)),
        loadedFolders = setOf(Folder.Inbox),
    )
    override suspend fun sync(mailbox: MailboxState) = loadMailbox()
    override suspend fun loadFolders() = listOf(AccountFolder(Folder("projects"), "Projects"), AccountFolder(Folder.Junk, "Junk email"))
    override suspend fun loadFolder(mailbox: MailboxState, folder: Folder): MailboxState = if (folder in mailbox.loadedFolders) mailbox else mailbox.copy(
        messages = mailbox.messages + delegate.message.copy(id = "project", folder = folder, subject = "Project message ${activeAccount!!.id}", unread = false),
        loadedFolders = mailbox.loadedFolders + folder,
    )
    override suspend fun photoOf(accountId: String, address: String?): ByteArray {
        photos++
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (activeAccount!!.id == "a") Color.RED else Color.BLUE)
        return ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            bitmap.recycle()
            stream.toByteArray()
        }
    }
}
