package it.maicol07.mmail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.test.platform.app.InstrumentationRegistry
import android.app.Activity
import android.content.Intent
import android.net.Uri
import it.maicol07.mmail.App
import it.maicol07.mmail.data.*
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class MailboxUiTest(
    private val languageTag: String,
    private val unread: String,
    private val back: String,
) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun locales(): List<Array<String>> = listOf(
            arrayOf("en", "Unread", "Back to messages"),
            arrayOf("it", "Da leggere", "Torna ai messaggi"),
        )
    }

    @get:Rule
    val compose = createComposeRule()
    private val provider = TestMailProvider()
    private val renderingPreferences = RenderingPreferences(RenderingOptions()) { }
    private val stashed = mutableMapOf<String, String>()
    private val composerStorage = ComposerStorage(emptyMap(), { _, _ -> }, { _, html -> "key".also { stashed[it] = html } }, { _, key -> stashed[key] }, { })
    private val originalLocale = java.util.Locale.getDefault()
    private var pickerIntent: Intent? = null
    private var pickerRequest = 0
    private val results = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            pickerRequest = requestCode
            pickerIntent = contract.createIntent(InstrumentationRegistry.getInstrumentation().targetContext, input)
        }
    }
    private val resultOwner = object : ActivityResultRegistryOwner { override val activityResultRegistry = results }

    @Before
    fun setResourceLocale() {
        // Compose Resources uses Locale.current in addition to the overridden Android configuration.
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag(languageTag))
    }

    @After
    fun restoreResourceLocale() {
        java.util.Locale.setDefault(originalLocale)
    }

    private fun showApp() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(languageTag))) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides resultOwner) {
                    Box(Modifier.requiredSize(400.dp, 800.dp).testTag("mailbox-root")) { App(provider, mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null), renderingPreferences, composerStorage = composerStorage) }
                }
            }
        }
    }

    @Test
    fun attachmentMetadataDoesNotDownloadFilesAndShareUsesTheSelectedFile() {
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText("file.pdf").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("PDF · ", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, provider.attachmentsOpened); assertEquals(0, provider.attachmentsShared) }
        compose.onNodeWithContentDescription(if (languageTag == "it") "Condividi file.pdf" else "Share file.pdf").performClick()
        compose.runOnIdle { assertEquals(1, provider.attachmentsShared) }
    }

    @Test
    fun onlyMessagesOpenedBeforeAreReadableOffline() {
        val savedCopy = if (languageTag == "it") "Copia salvata" else "Saved copy"
        val needsConnection = if (languageTag == "it") "Connettiti a Internet per leggerlo" else "Connect to the internet to read it"
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText(provider.fullBody).assertExists()
        compose.onNodeWithText(savedCopy, substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription(back).performClick()
        provider.offline = true
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText(savedCopy, substring = true).assertIsDisplayed()
        compose.onNodeWithText(provider.fullBody).assertExists()
        compose.onNodeWithText("file.pdf").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(back).performClick()
        compose.onNodeWithText("Message 1").performClick()
        compose.onNodeWithText(needsConnection, substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(back).assertDoesNotExist()
    }

    @Test
    fun attachmentSaveWaitsForDocumentSelectionAndCancellationDoesNotDownload() {
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText("file.pdf").performScrollTo()
        fun save() {
            compose.onNodeWithContentDescription(if (languageTag == "it") "Salva file.pdf" else "Save file.pdf").performClick()
        }
        save()
        compose.runOnIdle {
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, pickerIntent!!.action)
            assertEquals("application/pdf", pickerIntent!!.type)
            assertEquals("file.pdf", pickerIntent!!.getStringExtra(Intent.EXTRA_TITLE))
            assertEquals(0, provider.attachmentsSaved)
            results.dispatchResult(pickerRequest, ActivityResult(Activity.RESULT_CANCELED, null))
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, provider.attachmentsSaved) }
        save()
        compose.runOnIdle {
            results.dispatchResult(pickerRequest, ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.parse("content://test/document"))))
        }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, provider.attachmentsSaved); assertEquals("content://test/document", provider.savedDestination) }
    }

    @Test
    fun composerListsPickedFilesAndRemovesThem() {
        showApp()
        val italian = languageTag == "it"
        compose.onNodeWithText(if (italian) "Scrivi" else "Compose", useUnmergedTree = true).performClick()
        compose.onNodeWithText(if (italian) "Allega file" else "Attach files").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, pickerIntent!!.action)
            assertEquals(true, pickerIntent!!.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
            results.dispatchResult(pickerRequest, Activity.RESULT_OK, Intent().setData(Uri.parse("content://test/document")))
        }
        val remove = if (italian) "Rimuovi attachment" else "Remove attachment"
        compose.waitUntil { compose.onAllNodesWithContentDescription(remove).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(remove).performScrollTo().performClick()
        compose.onNodeWithContentDescription(remove).assertDoesNotExist()
    }

    @Test
    fun forwardQuotesTheMessageAndSendsBcc() {
        showApp()
        val italian = languageTag == "it"
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithContentDescription(if (italian) "Inoltra" else "Forward").performClick()
        compose.waitUntil { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(if (italian) "Cc/Ccn" else "Cc/Bcc").performClick()
        val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        fields[0].performTextInput("to@example.com")
        fields[2].performTextInput("hidden@example.com")
        compose.onNode(hasText(if (italian) "Invia" else "Send") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil { provider.sends == 1 }
        compose.runOnIdle {
            val sent = provider.sent!!
            assertEquals(DraftSource(provider.message.id, DraftKind.Forward), sent.source)
            assertEquals("to@example.com" to "hidden@example.com", sent.recipient to sent.bcc)
            assertEquals(true, provider.fullBody in sent.body)
        }
    }

    /** The WebView has no Compose semantics, so text goes through the focused window. */
    private fun type(text: String) {
        // Editor commands restart the keyboard connection, and the page reports edits asynchronously.
        Thread.sleep(500)
        InstrumentationRegistry.getInstrumentation().sendStringSync(text)
        Thread.sleep(500)
        compose.waitForIdle()
    }

    @Test
    fun signatureIsWrittenInAccountSettings() {
        showApp()
        val italian = languageTag == "it"
        compose.onNodeWithContentDescription(if (italian) "Apri cartelle" else "Open folders").performClick()
        compose.onNodeWithText(if (italian) "Impostazioni" else "Settings").performScrollTo().performClick()
        val accounts = if (italian) "Gestisci account" else "Manage accounts"
        compose.waitUntil(5_000) { compose.onAllNodesWithText(accounts).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(accounts).performScrollTo().performClick()
        compose.onNodeWithText(if (italian) "Firma" else "Signature").performScrollTo().performClick()
        // Taps are lost until the page has loaded.
        compose.waitUntil(15_000) {
            compose.onNodeWithTag("html-editor").performScrollTo().performTouchInput { click(androidx.compose.ui.geometry.Offset(60f, 60f)) }
            type("a")
            composerStorage.signature("test@example.com").startsWith("a", ignoreCase = true)
        }
    }

    @Test
    fun largeHtmlDraftSurvivesRecreationOutsideTheSavedState() {
        // Also taller than Compose can measure.
        composerStorage.updateSignature("test@example.com", "<table><tr><td>Original</td></tr></table>" + "<p>Paragraph</p>".repeat(5_000))
        val restoration = StateRestorationTester(compose)
        val cache = mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null)
        restoration.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(languageTag))) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides resultOwner) { App(provider, cache, renderingPreferences, composerStorage = composerStorage) }
            }
        }
        val italian = languageTag == "it"
        compose.onNodeWithText(if (italian) "Scrivi" else "Compose", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("html-editor").fetchSemanticsNodes().isNotEmpty() }
        val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        fields[0].performTextInput("to@example.com")
        fields[1].performTextInput("Hello")
        // Lets the page load and take its full height.
        Thread.sleep(2_000)
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(1, stashed.size)
        compose.onNode(hasText(if (italian) "Invia" else "Send") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { provider.sends == 1 }
        compose.runOnIdle { assertEquals(true, "<td>Original</td>" in provider.sent!!.htmlBody!!) }
    }

    @Test
    fun htmlComposerEditsAroundTheSignatureAndTheForwardedMessage() {
        composerStorage.updateSignature("test@example.com", "<b>Ann</b>")
        provider.htmlBody = "<table><tr><td>Original</td></tr></table><img src=\"https://example.com/a.png\">"
        showApp()
        val italian = languageTag == "it"
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithContentDescription(if (italian) "Inoltra" else "Forward").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("html-editor").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[0].performTextInput("to@example.com")
        val bold = compose.onNodeWithContentDescription(if (italian) "Grassetto" else "Bold")
        compose.waitUntil(10_000) {
            compose.onNodeWithTag("html-editor").performScrollTo().performTouchInput { click(androidx.compose.ui.geometry.Offset(60f, 60f)) }
            compose.onAllNodesWithContentDescription(if (italian) "Grassetto" else "Bold").fetchSemanticsNodes().isNotEmpty()
        }
        bold.performClick()
        compose.waitUntil(5_000) { runCatching { bold.assertIsOn() }.isSuccess }
        type("hi")
        bold.performClick()
        compose.waitUntil(5_000) { runCatching { bold.assertIsOff() }.isSuccess }
        type(" @test")
        val suggestion = hasText("Test sender") and hasClickAction() and hasAnyAncestor(isDialog())
        compose.waitUntil(5_000) { compose.onAllNodes(suggestion).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(suggestion).performClick()
        type("ok")
        compose.onNode(hasText(if (italian) "Invia" else "Send") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { provider.sends == 1 }
        compose.runOnIdle {
            val sent = provider.sent!!
            val html = sent.htmlBody!!
            assertEquals("to@example.com, sender@example.com", sent.recipient)
            assertEquals(html, true, "<b>hi</b>" in html.lowercase())
            assertEquals(sent.body, true, sent.body.startsWith("hi @Test sender ok", ignoreCase = true))
            val order = listOf("sender", "<b>Ann</b>", "<td>Original</td>", "https://example.com/a.png").map(html::indexOf)
            assertEquals(html, order.sorted().filter { it >= 0 }, order)
        }
    }

    @Test
    fun recipientAndMentionSuggestionsFillTheDraft() {
        renderingPreferences.update(RenderingOptions(htmlComposer = false))
        showApp()
        val italian = languageTag == "it"
        compose.onNodeWithText(if (italian) "Scrivi" else "Compose", useUnmergedTree = true).performClick()
        val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        val suggestion = hasText("Test sender") and hasClickAction() and hasAnyAncestor(isDialog())
        fun choose() {
            compose.waitUntil(5_000) { compose.onAllNodes(suggestion).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(suggestion).performClick()
        }
        val remove = if (italian) "Rimuovi sender@example.com" else "Remove sender@example.com"
        fields[0].performTextInput("test sen")
        choose()
        compose.onNodeWithContentDescription(remove).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithContentDescription(remove).assertDoesNotExist()
        fields[1].performTextInput("Hello")
        fields[2].performScrollTo().performTextInput("Hi @test")
        choose()
        compose.onNode(hasText(if (italian) "Invia" else "Send") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil { provider.sends == 1 }
        compose.runOnIdle {
            assertEquals("sender@example.com", provider.sent!!.recipient)
            assertEquals("Hi @Test sender ", provider.sent!!.body)
        }
    }

    @Test
    fun composerClosesWhenTheScreenIsRecreatedWhileSending() {
        renderingPreferences.update(RenderingOptions(htmlComposer = false))
        val gate = CompletableDeferred<Unit>()
        provider.sendGate = gate
        val restoration = StateRestorationTester(compose)
        val cache = mailboxCache(InstrumentationRegistry.getInstrumentation().targetContext, null)
        restoration.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(languageTag))) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides resultOwner) { App(provider, cache, renderingPreferences) }
            }
        }
        val italian = languageTag == "it"
        compose.onNodeWithText(if (italian) "Scrivi" else "Compose", useUnmergedTree = true).performClick()
        val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
        listOf("to@example.com", "Hello", "Body").forEachIndexed { index, text -> fields[index].performScrollTo().performTextInput(text) }
        compose.onNode(hasText(if (italian) "Invia" else "Send") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil { provider.sends == 1 }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Hello").assertExists()
        compose.runOnIdle { gate.complete(Unit) }
        compose.waitUntil { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(1, provider.sends) }
    }

    @Test
    fun messageListExtendsToTheBottomOfThePage() {
        showApp()
        val page = compose.onNodeWithTag("mailbox-root").getUnclippedBoundsInRoot()
        val list = compose.onNodeWithTag("message-list").getUnclippedBoundsInRoot()
        assertEquals(page.bottom.value, list.bottom.value, 0.5f)
    }

    @Test
    fun unreadFilterAndNavigationKeepTheOpenedMessageVisible() {
        showApp()
        val unreadOption = compose.onNode(hasText(unread) and isSelectable())
        compose.onNodeWithTag("message-filter").performClick()
        unreadOption.assertIsNotSelected().performClick()
        compose.onNodeWithTag("message-filter").performClick()
        unreadOption.assertIsSelected().performClick()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithContentDescription(back).assertIsDisplayed()
        compose.onNodeWithText(provider.message.body).assertExists()
        compose.onNodeWithContentDescription(back).performClick()
        compose.onNodeWithText(provider.message.subject).assertDoesNotExist()
    }

    @Test
    fun olderMessagesLoadAtTheEndWithoutBlockingNavigation() {
        provider.nextPageGate = CompletableDeferred()
        showApp()
        compose.runOnIdle { assertEquals(0, provider.pagesLoaded) }
        compose.onNodeWithTag("message-list").performScrollToIndex(20)
        compose.waitUntil { provider.pagesLoaded == 1 }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithTag("message-list").performScrollToIndex(0)
        compose.onNodeWithTag("message-filter").assertIsDisplayed()
        compose.runOnIdle { provider.nextPageGate?.complete(Unit) }
        compose.onNodeWithTag("message-list").performScrollToNode(hasText(provider.olderMessage.subject))
        compose.onNodeWithText(provider.olderMessage.subject).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, provider.pagesLoaded) }
    }

    @Test
    fun failedPaginationStopsAndPullToRefreshRemainsAvailable() {
        provider.failNextPage = true
        showApp()
        compose.onNodeWithTag("message-list").performScrollToIndex(20)
        compose.waitUntil { provider.pagesLoaded == 1 }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, provider.pagesLoaded) }
        compose.onNodeWithTag("message-list").performScrollToIndex(0)
        compose.onNodeWithTag("message-list").performTouchInput { swipeDown() }
        compose.waitUntil { provider.mailboxLoads == 2 }
    }

    @Test
    fun eachSwipeRunsItsConfiguredActionOnce() {
        renderingPreferences.update(RenderingOptions(swipeLeft = SwipeAction.ToggleRead, swipeRight = SwipeAction.ToggleStar))
        showApp()
        val row = compose.onNodeWithText(provider.message.subject)
        row.performTouchInput { swipeRight(startX = 0f, endX = 900f) }
        compose.waitUntil { provider.changes.isNotEmpty() }
        compose.waitForIdle()
        row.performTouchInput { swipeLeft(startX = right, endX = -900f) }
        compose.waitUntil { provider.changes.size > 1 }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("starred=true", "read=true"), provider.changes) }
    }

    @Test
    fun selectedMessagesMoveTogetherAndOnlyTheRejectedOneStaysSelected() {
        val italian = languageTag == "it"
        provider.rejectedMove = "page-1"
        showApp()
        compose.onNodeWithText(provider.message.subject).performTouchInput { longClick() }
        compose.onNodeWithText("Message 1").performClick()
        compose.onNodeWithText("Message 2").performClick()
        compose.runOnIdle { assertEquals(0, provider.messageLoads) }
        compose.onNodeWithContentDescription(if (italian) "3 selezionati" else "3 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription(if (italian) "Archivia" else "Archive").performClick()
        compose.onNodeWithText(if (italian) "Alcuni messaggi non sono stati modificati" else "Some messages were not changed").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("test-id" to Folder.Archive, "page-2" to Folder.Archive), provider.moves) }
        compose.onNodeWithText(if (italian) "Chiudi" else "Close").performClick()
        compose.onNodeWithContentDescription(if (italian) "1 selezionato" else "1 selected").assertIsDisplayed()
        compose.onNodeWithText(if (italian) "Annulla" else "Undo").performClick()
        compose.waitUntil { provider.moves.size == 4 }
        compose.onNodeWithContentDescription(if (italian) "Annulla selezione" else "Clear selection").performClick()
        compose.onNodeWithTag("message-filter").assertIsDisplayed()
        compose.onNodeWithText("Message 2").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun accessibilityActionSelectsAndTheMenuMovesToAFolder() {
        val italian = languageTag == "it"
        showApp()
        val select = if (italian) "Seleziona" else "Select"
        val row = compose.onNode(SemanticsMatcher("has the select action") { node ->
            node.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { it.label == select }
        } and hasText(provider.message.subject))
        row.performCustomAccessibilityActionWithLabel(select)
        compose.onNodeWithContentDescription(if (italian) "Altre azioni" else "More actions").performClick()
        compose.onNodeWithText(if (italian) "Sposta" else "Move").performClick()
        compose.onNodeWithText(if (italian) "Archivio" else "Archive").performClick()
        compose.waitUntil { provider.moves.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf("test-id" to Folder.Archive), provider.moves) }
    }

    @Test
    fun screenReadersGetLabelsUnreadStateAndHeadings() {
        val italian = languageTag == "it"
        showApp()
        val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val row = compose.onNode(hasText(provider.message.subject) and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        compose.onNode(hasContentDescription(if (italian) "Scrivi" else "Compose") and hasClickAction()).assertIsDisplayed()
        row.assert(hasContentDescription(unread)).assert(!SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        compose.onNode(isHeading and hasText(if (italian) "Posta in arrivo" else "Inbox")).assertIsDisplayed()
        row.performClick()
        compose.onNode(isHeading and hasText(provider.message.subject)).assertIsDisplayed()
        compose.onNodeWithContentDescription(if (italian) "Preferiti" else "Starred").assertIsOff().performClick().assertIsOn()
    }

    @Test
    fun sharedTransitionRoundTripAndAttachmentChipRemainInteractive() {
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText("file.pdf").performScrollTo().assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(1, provider.attachmentsOpened) }
        compose.onNodeWithContentDescription(back).performClick()
        compose.onNodeWithText(provider.message.subject).assertIsDisplayed()
        compose.onNodeWithText("file.pdf").assertHasClickAction()
    }

    @Test
    fun htmlBodyKeepsAttachmentsAndBackNavigationReachable() {
        provider.htmlBody = "<h1>Formatted email</h1><table><tr><td><b>HTML content</b></td></tr></table>" +
            "<p>Long paragraph for scrolling</p>".repeat(40)
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        val rootBounds = compose.onNodeWithTag("mailbox-root").getUnclippedBoundsInRoot()
        val htmlBounds = compose.onNodeWithTag("message-html").getUnclippedBoundsInRoot()
        assertEquals(rootBounds.left.value, htmlBounds.left.value, 0.5f)
        assertEquals(rootBounds.right.value, htmlBounds.right.value, 0.5f)
        compose.onNodeWithText("file.pdf").performScrollTo().assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(1, provider.attachmentsOpened) }
        compose.onNodeWithContentDescription(back).performClick()
        compose.onNodeWithText(provider.message.subject).assertIsDisplayed()
    }

    @Test
    fun messagePermissionsRemainLocalAndPlainTextCanReplaceHtml() {
        provider.htmlBody = "<p>Formatted content</p>"
        val content = if (languageTag == "it") "Contenuto messaggi" else "Message content"
        val images = if (languageTag == "it") "Immagini" else "Images"
        val styles = if (languageTag == "it") "Stili esterni" else "External styles"
        val plain = if (languageTag == "it") "Mostra testo semplice" else "Show plain text"
        val blocked = if (languageTag == "it") "Immagini e stili remoti bloccati" else "Remote images and styles blocked"
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText(blocked).assertIsDisplayed()
        compose.onNodeWithContentDescription(content).performClick()
        compose.onNodeWithText(images).performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(styles).performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText(blocked).assertDoesNotExist()
        compose.runOnIdle { assertEquals(RenderingOptions(), renderingPreferences.options) }
        compose.onNodeWithText(plain).performScrollTo().performClick()
        compose.onNodeWithTag("message-html").assertDoesNotExist()
        compose.onNodeWithText(provider.message.body).assertExists()
    }

    @Test
    fun plainTextToHtmlKeepsTheOpenMessageAndDoesNotReloadTheMailbox() {
        provider.fullBody = "Notification paragraph\n".repeat(100)
        provider.htmlBody = "<p>Notification paragraph</p>".repeat(60)
        val plain = if (languageTag == "it") "Mostra testo semplice" else "Show plain text"
        val formatted = if (languageTag == "it") "Mostra messaggio formattato" else "Show formatted message"
        val content = if (languageTag == "it") "Contenuto messaggi" else "Message content"
        showApp()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithContentDescription(content).performClick()
        compose.onNodeWithText(plain).performScrollTo().performClick()
        val toggle = compose.onNodeWithText(formatted).performScrollTo()
        val previousTop = toggle.getUnclippedBoundsInRoot().top.value
        toggle.performClick()
        compose.waitUntil(10_000) {
            val bounds = compose.onNodeWithTag("message-html").getUnclippedBoundsInRoot()
            bounds.bottom.value - bounds.top.value > 100f
        }
        compose.onNodeWithContentDescription(back).assertIsDisplayed()
        compose.onNodeWithText(provider.message.subject).assertExists()
        assertEquals(previousTop, compose.onNodeWithText(plain).getUnclippedBoundsInRoot().top.value, 1f)
        compose.runOnIdle {
            assertEquals(1, provider.mailboxLoads)
            assertEquals(1, provider.messageLoads)
        }
    }

    @Test
    fun conversationsStackInTheReaderAndMoveTogether() {
        provider.addEarlierMessage()
        showApp()
        val italian = languageTag == "it"
        compose.onNodeWithText("Earlier sender").assertDoesNotExist()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithText("Earlier sender").performScrollTo().performClick()
        // The earlier message expands in place and the newest one collapses.
        compose.onNodeWithText("earlier@example.com").assertExists()
        compose.onNodeWithText(provider.message.address).assertDoesNotExist()
        compose.onNodeWithText(provider.message.sender).assertExists()
        compose.onNodeWithContentDescription(if (italian) "Archivia" else "Archive").performClick()
        compose.onNodeWithText(if (italian) "Annulla" else "Undo").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            val ids = listOf(provider.message.id, "earlier")
            assertEquals(ids.map { it to Folder.Archive } + ids.map { it to Folder.Inbox }, provider.moves)
        }
        compose.onNodeWithText(provider.message.subject).assertIsDisplayed()
    }

    @Test
    fun settingsDefaultsApplyWhenOpeningAnHtmlMessage() {
        provider.htmlBody = "<p>Formatted content</p>"
        val menu = if (languageTag == "it") "Apri cartelle" else "Open folders"
        val settings = if (languageTag == "it") "Impostazioni" else "Settings"
        val images = if (languageTag == "it") "Immagini" else "Images"
        val navigateBack = if (languageTag == "it") "Indietro" else "Back"
        val content = if (languageTag == "it") "Contenuto messaggi" else "Message content"
        showApp()
        compose.onNodeWithContentDescription(menu).performClick()
        compose.onNodeWithText(settings).performScrollTo().performClick()
        // The rail navigates to settings after its ripple delay, so the first settings node appears later.
        compose.waitUntil { compose.onAllNodesWithText(content).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(content).performClick()
        compose.onNodeWithText(images).performScrollTo().performClick().assertIsOn()
        compose.runOnIdle { assertEquals(RenderingOptions(images = true), renderingPreferences.options) }
        compose.onNodeWithContentDescription(navigateBack).performClick()
        compose.onNodeWithContentDescription(navigateBack).performClick()
        compose.onNodeWithText(provider.message.subject).performClick()
        compose.onNodeWithContentDescription(content).performClick()
        compose.onNodeWithText(images).performScrollTo().assertIsOn()
    }
}

internal class TestMailProvider : MailProvider {
    val message = Mail("test-id", "Test sender", "sender@example.com", "Test subject", "Test body", unread = true, hasAttachments = true)
    val olderMessage = message.copy(id = "older-id", subject = "Older subject", unread = false, hasAttachments = false)
    private var mailbox = MailboxState(listOf(message.copy(body = "Preview")) + (1..19).map {
        message.copy(id = "page-$it", subject = "Message $it", unread = false, hasAttachments = false)
    }, mapOf(Folder.Inbox to "next-page"))
    val changes = mutableListOf<String>()
    var attachmentsOpened = 0
    var attachmentsShared = 0
    var attachmentsSaved = 0
    var savedDestination: String? = null
    var pagesLoaded = 0
    var mailboxLoads = 0
    var failNextPage = false
    var htmlBody: String? = null
    var fullBody = message.body
    var messageLoads = 0
    var offline = false
    var nextPageGate: CompletableDeferred<Unit>? = null
    override val configured = true
    override suspend fun restoreAccount(): String = "test@example.com"
    override suspend fun signIn(): String = "test@example.com"
    override suspend fun signOut() = Unit
    override suspend fun loadMailbox(): MailboxState {
        mailboxLoads++
        return mailbox
    }
    override suspend fun sync(mailbox: MailboxState): MailboxState = loadMailbox()
    override suspend fun loadMore(mailbox: MailboxState, folder: Folder): MailboxState {
        pagesLoaded++
        nextPageGate?.await()
        if (failNextPage) throw MailProviderException(MailFailure.Network)
        this.mailbox = mailbox.copy(messages = mailbox.messages + olderMessage, nextPages = mailbox.nextPages - folder)
        return this.mailbox
    }
    override suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?): MailboxState =
        mailbox.withSearchResults(folder, query, emptyList(), null)
    override suspend fun loadMessage(mail: Mail): Mail {
        if (offline) throw MailProviderException(MailFailure.Network)
        messageLoads++
        return mail.copy(body = fullBody, htmlBody = htmlBody)
    }
    override suspend fun setRead(id: String, read: Boolean) { changes += "read=$read"; mailbox = mailbox.setRead(id, read) }
    override suspend fun setStarred(id: String, starred: Boolean) { changes += "starred=$starred"; mailbox = mailbox.toggleStar(id) }
    val moves = mutableListOf<Pair<String, Folder>>()
    /** Turns [message] into the latest of a conversation. */
    fun addEarlierMessage() {
        val latest = message.copy(receivedAt = 2, conversationId = "conversation")
        val earlier = latest.copy(id = "earlier", sender = "Earlier sender", address = "earlier@example.com", unread = false, hasAttachments = false, receivedAt = 1)
        mailbox = mailbox.copy(messages = listOf(latest, earlier) + mailbox.messages.drop(1))
    }
    var rejectedMove: String? = null
    override suspend fun move(id: String, destination: Folder) {
        if (id == rejectedMove) throw MailProviderException(MailFailure.Rejected)
        moves += id to destination
        mailbox = mailbox.move(id, destination)
    }
    var sends = 0
    var sent: Draft? = null
    var sendGate: CompletableDeferred<Unit>? = null
    override suspend fun send(draft: Draft) {
        sends++
        sent = draft
        sendGate?.await()
    }
    override suspend fun loadAttachments(mail: Mail): List<MailAttachment> = listOf(MailAttachment("file", "file.pdf", "application/pdf", size = 2048))
    override suspend fun openAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) { attachmentsOpened++ }
    override suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String, onProgress: (Long) -> Unit) { attachmentsSaved++; savedDestination = destination }
    override suspend fun shareAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) { attachmentsShared++ }
}
