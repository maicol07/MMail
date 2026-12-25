package it.maicol07.mmail.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.intl.LocaleList
import androidx.test.platform.app.InstrumentationRegistry
import it.maicol07.mmail.App
import it.maicol07.mmail.data.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** What the composition keeps while its sender, draft or screen changes. */
class ComposerStateTest {
    @get:Rule val compose = createComposeRule()
    private val restoration = StateRestorationTester(compose)
    private val originalLocale = java.util.Locale.getDefault()

    // Compose Resources also reads Locale.current, so a non-English device would otherwise override the test locale.
    @Before fun useEnglish() = java.util.Locale.setDefault(java.util.Locale.ENGLISH)

    @After fun restoreLocale() = java.util.Locale.setDefault(originalLocale)

    private fun show(provider: MailProvider, signatures: Map<String, String> = emptyMap()) {
        val cache = mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null)
        val preferences = RenderingPreferences(RenderingOptions(htmlComposer = false)) {}
        val storage = ComposerStorage(signatures, { _, _ -> }, { _, _ -> "key" }, { _, _ -> null }, {})
        restoration.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                App(provider, cache, preferences, composerStorage = storage)
            }
        }
    }

    private fun composer() = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))

    private fun changeSender(from: String, to: String) {
        compose.onNode(hasText(from) and hasClickAction() and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        compose.onNode(hasText(to) and hasClickAction() and hasAnyAncestor(isPopup())).performClick()
    }

    @Test
    fun changingSenderReplacesTheSignatureOnlyWhileNothingIsWritten() {
        show(MultipleAccountsProvider(), mapOf("a" to "Signed Ann", "b" to "Signed Bob"))
        compose.onNodeWithTag("toolbar-account-switcher").performClick()
        compose.onNodeWithContentDescription("Switch to All accounts").performClick()
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        composer()[2].assertTextContains("Signed Ann", substring = true)
        changeSender("a@example.com", "b@example.com")
        composer()[2].assertTextContains("Signed Bob", substring = true)
        composer()[2].performScrollTo().performTextReplacement("Written text")
        changeSender("b@example.com", "a@example.com")
        composer()[2].assertTextContains("Written text")
        // Both the text and its sender survive closing the composer and recreating the screen.
        compose.onNodeWithContentDescription("Close").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        composer()[2].assertTextContains("Written text")
        compose.onNode(hasText("a@example.com") and hasClickAction() and hasAnyAncestor(isDialog())).assertExists()
    }

    @Test
    fun resumedDraftKeepsItsServerCopyThroughRecreation() {
        val provider = DraftsProvider()
        show(provider)
        openDraft()
        composer()[1].assertTextContains("Unfinished")
        restoration.emulateSavedInstanceStateRestore()
        composer()[1].assertTextContains("Unfinished")
        compose.onNode(hasText("Send") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { provider.sentDrafts.isNotEmpty() }
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf("server-draft"), provider.sentDrafts) }
        // The next composition starts empty.
        compose.onNodeWithText("Compose", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Unfinished").assertDoesNotExist()
    }

    @Test
    fun discardingAResumedDraftDeletesItAndClosesTheComposer() {
        val provider = DraftsProvider()
        show(provider)
        openDraft()
        compose.onNodeWithContentDescription("Discard draft").performClick()
        compose.onNodeWithText("Discard", substring = false).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf("server-draft"), provider.deletedDrafts) }
    }

    private fun openDraft() {
        compose.onNodeWithContentDescription("Open folders").performClick()
        compose.onNode(hasText("Drafts") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Unfinished").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Unfinished").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }
    }
}

private class DraftsProvider(private val delegate: MailProvider = TestMailProvider()) : MailProvider by delegate {
    val sentDrafts = mutableListOf<String>()
    val deletedDrafts = mutableListOf<String>()
    override val savesDrafts = true
    override suspend fun sync(mailbox: MailboxState) = MailboxState(
        listOf(Mail("draft-message", "Test", "test@example.com", "Unfinished", "Draft body", folder = Folder.Drafts, recipient = "to@example.com")),
        loadedFolders = setOf(Folder.Inbox, Folder.Drafts),
    )
    override suspend fun loadFolder(mailbox: MailboxState, folder: Folder) = mailbox.copy(loadedFolders = mailbox.loadedFolders + folder)
    override suspend fun draftId(mail: Mail) = "server-draft"
    override suspend fun saveDraft(id: String?, draft: Draft) = id ?: "new-draft"
    override suspend fun sendDraft(id: String, draft: Draft) { sentDrafts += id }
    override suspend fun deleteDraft(id: String) { deletedDrafts += id }
}
