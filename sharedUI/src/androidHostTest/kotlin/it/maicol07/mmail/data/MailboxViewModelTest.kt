package it.maicol07.mmail.data

import it.maicol07.mmail.ui.components.downloadFraction
import it.maicol07.mmail.ui.views.mailbox.CompositionEnd
import it.maicol07.mmail.ui.views.mailbox.EndedComposition
import it.maicol07.mmail.ui.views.mailbox.MailboxViewModel
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxViewModelTest {
    @Test fun documentPickerResultWaitsForAnInFlightMailboxOperation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider()
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            val message = viewModel.mailbox.messages.single().let { it.copy(attachments = provider.loadAttachments(it)) }
            viewModel.prepareAttachmentSave(message, message.attachments.single())
            val gate = CompletableDeferred<Unit>()
            viewModel.perform { gate.await() }
            viewModel.finishAttachmentSave("content://test/document")
            advanceUntilIdle()
            assertEquals(0, provider.saves)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, provider.saves)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun documentPickerCancellationAndAccountSwitchCannotSaveThroughTheWrongAccount() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider()
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            val message = viewModel.mailbox.messages.single().let { it.copy(attachments = provider.loadAttachments(it)) }
            val file = message.attachments.single()
            viewModel.prepareAttachmentSave(message, file)
            viewModel.perform { viewModel.saveAttachment(null) }
            advanceUntilIdle()
            assertEquals(0, provider.saves)
            viewModel.prepareAttachmentSave(message, file)
            viewModel.perform { viewModel.selectAccount("b") }
            advanceUntilIdle()
            viewModel.perform { viewModel.saveAttachment("content://test/document") }
            advanceUntilIdle()
            assertEquals(0, provider.saves)
            assertEquals(MailFailure.Authentication, viewModel.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun failedAttachmentOpenKeepsSelectionAvailableAndReportsFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider().apply { attachmentFailure = MailFailure.NoAttachmentApp }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            viewModel.perform { viewModel.openAttachments(viewModel.mailbox.messages.single()) }
            advanceUntilIdle()
            val selection = viewModel.uiState.value.attachments!!
            viewModel.perform { viewModel.openAttachment(selection.second.single()) }
            advanceUntilIdle()
            assertEquals(selection, viewModel.uiState.value.attachments)
            assertEquals(MailFailure.NoAttachmentApp, viewModel.uiState.value.failure)
            assertFalse(viewModel.uiState.value.busy)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun downloadProgressBelongsToOneMessageAndClearsAfterFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val gate = CompletableDeferred<Unit>()
            val provider = AccountsProvider().apply { downloadGate = gate; attachmentFailure = MailFailure.Network }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            val message = viewModel.mailbox.messages.single().let { it.copy(attachments = provider.loadAttachments(it)) }
            val file = message.attachments.single()
            viewModel.perform { viewModel.openAttachment(message, file) }
            advanceUntilIdle()
            val download = viewModel.uiState.value.download!!
            assertEquals(512, download.bytesFor(message, file))
            assertNull(download.bytesFor(message.copy(id = "other"), file))
            gate.complete(Unit)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.download)
            assertEquals(MailFailure.Network, viewModel.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun downloadFractionIsIndeterminateWithoutAReliableSize() {
        assertEquals(0.5f, downloadFraction(512, 1024))
        assertEquals(1f, downloadFraction(1024, 1024))
        listOf(0L to 1024L, 2048L to 1024L, 512L to null, 0L to 0L).forEach { (bytes, size) -> assertNull(downloadFraction(bytes, size)) }
    }

    @Test fun attachmentSelectionClosesAfterOpeningAndIsClearedOnAccountSwitch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val viewModel = MailboxViewModel(AccountsProvider(), testMailboxCache())
            advanceUntilIdle()
            viewModel.perform { viewModel.openAttachments(viewModel.mailbox.messages.single()) }
            advanceUntilIdle()
            val file = viewModel.uiState.value.attachments!!.second.single()
            viewModel.perform { viewModel.openAttachment(file) }
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.attachments)
            viewModel.perform { viewModel.openAttachments(viewModel.mailbox.messages.single()) }
            advanceUntilIdle()
            viewModel.perform { viewModel.selectAccount("b") }
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.attachments)
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun isolatesIdenticalAccountAndMessageIdsAcrossProviders() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val outlook = AccountsProvider()
            val google = AccountsProvider(ProviderKind.Google)
            val combined = CombinedMailProvider(ProviderRegistry(listOf(outlook, google)), { "Google:a" }, {})
            val viewModel = MailboxViewModel(combined, testMailboxCache())
            advanceUntilIdle()
            assertEquals("Google:a", viewModel.uiState.value.accountId)
            viewModel.mailbox = viewModel.mailbox.setRead("same-id", true)
            viewModel.perform { viewModel.selectAccount("Outlook:a") }
            advanceUntilIdle()
            assertTrue(viewModel.mailbox.messages.single().unread)
            viewModel.perform { viewModel.selectAccount("Google:a") }
            advanceUntilIdle()
            assertFalse(viewModel.mailbox.messages.single().unread)
            viewModel.perform { viewModel.signOut() }
            advanceUntilIdle()
            assertEquals(setOf("Outlook:a", "Outlook:b", "Google:b"), viewModel.uiState.value.accounts.map { it.id }.toSet())
            assertEquals("Google:b", viewModel.uiState.value.accountId)
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun switchesAccountsWithoutMixingMessagesAndOnlyRemovesTheSignedOutAccount() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider()
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            assertEquals("a", viewModel.uiState.value.accountId)
            assertEquals("a", viewModel.mailbox.messages.single().sender)
            viewModel.mailbox = viewModel.mailbox.setRead("same-id", true)
            viewModel.perform { viewModel.selectAccount("b") }
            advanceUntilIdle()
            assertEquals("b", viewModel.uiState.value.accountId)
            assertEquals("b", viewModel.mailbox.messages.single().sender)
            assertTrue(viewModel.mailbox.messages.single().unread)
            viewModel.perform { viewModel.selectAccount("a") }
            advanceUntilIdle()
            assertFalse(viewModel.mailbox.messages.single().unread)
            viewModel.perform { viewModel.signOut() }
            advanceUntilIdle()
            assertEquals(listOf("b"), viewModel.uiState.value.accounts.map { it.id })
            assertEquals("b", viewModel.uiState.value.accountId)
            assertEquals("b", viewModel.mailbox.messages.single().sender)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun oneProviderFailingToRestoreKeepsOtherAccountsUsableAndReportsIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val failing = object : AccountMailProvider by AccountsProvider(ProviderKind.ExchangeActiveSync) {
                override suspend fun restoreAccount(): String? = throw MailProviderException(MailFailure.Authentication)
            }
            val combined = CombinedMailProvider(ProviderRegistry(listOf(failing, AccountsProvider(ProviderKind.Google))), { null }, {})
            val viewModel = MailboxViewModel(combined, testMailboxCache())
            advanceUntilIdle()
            assertEquals("ExchangeActiveSync:a", viewModel.uiState.value.accountId)
            assertEquals(1, viewModel.mailbox.messages.size)
            assertEquals(MailFailure.Authentication, viewModel.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun sendingInvalidatesOnlySentItems() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val viewModel = MailboxViewModel(AccountsProvider(), testMailboxCache())
            advanceUntilIdle()
            viewModel.mailbox = viewModel.mailbox.copy(loadedFolders = setOf(Folder.Inbox, Folder.Sent), nextPages = mapOf(Folder.Sent to "next"))
            viewModel.perform { viewModel.send(Draft("to@example.com", "Subject", "Body", null)) }
            advanceUntilIdle()
            assertEquals(setOf(Folder.Inbox), viewModel.mailbox.loadedFolders)
            assertTrue(viewModel.mailbox.nextPages.isEmpty())
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun exclusiveOperationsAreIgnoredWhileOthersAreQueued() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val viewModel = MailboxViewModel(AccountsProvider(), testMailboxCache())
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            var sends = 0
            viewModel.perform { gate.await() }
            viewModel.performExclusive { sends++ }
            gate.complete(Unit)
            advanceUntilIdle()
            viewModel.performExclusive { sends++ }
            viewModel.performExclusive { sends++ }
            advanceUntilIdle()
            assertEquals(1, sends)
            assertFalse(viewModel.uiState.value.busy)
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun serializesOperationsAndSurfacesFailuresWithoutChangingMailbox() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val viewModel = MailboxViewModel(AccountsProvider(), testMailboxCache())
            advanceUntilIdle()
            val previous = viewModel.mailbox
            var secondOperation = false
            viewModel.perform { throw MailProviderException(MailFailure.Network) }
            viewModel.perform { secondOperation = true }
            advanceUntilIdle()
            // Queued actions still run after an earlier failure; nothing is silently dropped.
            assertTrue(secondOperation)
            assertEquals(previous, viewModel.mailbox)
            assertEquals(MailFailure.Network, viewModel.uiState.value.failure)
            assertFalse(viewModel.uiState.value.busy)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun restartShowsTheCachedMailboxWhenRefreshFails() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val cache = testMailboxCache()
            val online = MailboxViewModel(AccountsProvider(), cache)
            advanceUntilIdle()
            val offline = object : AccountMailProvider by AccountsProvider() {
                override suspend fun loadMailbox(): MailboxState = throw MailProviderException(MailFailure.Network)
                override suspend fun sync(mailbox: MailboxState): MailboxState = throw MailProviderException(MailFailure.Network)
            }
            val restarted = MailboxViewModel(offline, cache)
            advanceUntilIdle()
            assertEquals(online.mailbox, restarted.mailbox)
            assertEquals(MailFailure.Network, restarted.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test
    fun signOutDeletesOnlyTheSelectedAccountCache() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val cache = testMailboxCache()
            val viewModel = MailboxViewModel(AccountsProvider(), cache)
            advanceUntilIdle()
            viewModel.perform { viewModel.selectAccount("b") }
            advanceUntilIdle()
            assertNotNull(cache.load("b"))
            viewModel.perform { viewModel.signOut() }
            advanceUntilIdle()
            assertNull(cache.load("b"))
            assertEquals("a", cache.load("a")?.messages?.single()?.sender)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun serverSearchPagesItsOwnCursorAndNeverPersistsReadOnlyHits() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val cache = testMailboxCache()
            val viewModel = MailboxViewModel(AccountsProvider(), cache)
            advanceUntilIdle()
            viewModel.perform { viewModel.search(Folder.Starred, "Subject") }
            advanceUntilIdle()
            assertNull(viewModel.mailbox.search)
            viewModel.perform { viewModel.search(Folder.Inbox, " Subject ") }
            advanceUntilIdle()
            assertEquals("1", viewModel.mailbox.searchFor(Folder.Inbox, "Subject")?.next)
            assertNull(viewModel.mailbox.searchFor(Folder.Inbox, "Other"))
            viewModel.perform { viewModel.searchMore(Folder.Inbox, "Subject") }
            advanceUntilIdle()
            assertEquals(listOf("same-id", "hit-0", "hit-1"), viewModel.mailbox.messages.map { it.id })
            assertNull(viewModel.mailbox.search?.next)
            assertEquals(listOf("same-id", "hit-0"), cache.load("a")?.messages?.map { it.id })
        } finally { Dispatchers.resetMain() }
    }

    @Test fun autosaveUpdatesOneServerDraftAndSendingItSkipsLaterQueuedSaves() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider()
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            viewModel.newDraft()
            viewModel.autosave(Draft("", "Hi", "", null))
            viewModel.autosave(Draft("", "Hi", "Body", null))
            advanceUntilIdle()
            viewModel.autosave(Draft("", "Hi", "Body", null))
            assertEquals(listOf("save:null", "save:draft-1"), provider.draftCalls)
            val gate = CompletableDeferred<Unit>()
            viewModel.perform { gate.await() }
            viewModel.perform { viewModel.send(Draft("to@example.com", "Hi", "Body", null)) }
            // Queued while the send waits; it must not recreate the draft after sending.
            viewModel.autosave(Draft("to@example.com", "Hi", "Body", null))
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("save:null", "save:draft-1", "send:draft-1"), provider.draftCalls)
            viewModel.performExclusive { viewModel.send(Draft("to@example.com", "Next", "Body", null)) }
            advanceUntilIdle()
            assertEquals(3, provider.draftCalls.size)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun sendingAttachmentsReusesTheDraftCreatedByAFailedAttempt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider().apply { uploadFailure = MailFailure.AttachmentTooLarge }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            val files = listOf(OutgoingAttachment("content://test/a", "a.txt", "text/plain", 1))
            viewModel.performExclusive { viewModel.send(Draft("to@example.com", "Hi", "Body", null), files) }
            advanceUntilIdle()
            assertEquals(MailFailure.AttachmentTooLarge, viewModel.uiState.value.failure)
            assertEquals(listOf("save:null", "upload:draft-1:a.txt"), provider.draftCalls)
            provider.uploadFailure = null
            viewModel.performExclusive { viewModel.send(Draft("to@example.com", "Hi", "Body", null), files) }
            advanceUntilIdle()
            assertEquals(listOf("save:null", "upload:draft-1:a.txt", "upload:draft-1:a.txt"), provider.draftCalls)
            assertNull(viewModel.uiState.value.draftId)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun forwardsAreSentThroughAServerDraft() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider()
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            viewModel.performExclusive { viewModel.send(Draft("to@example.com", "Fwd: Hi", "Body", DraftSource("original", DraftKind.Forward))) }
            advanceUntilIdle()
            assertEquals(listOf("save:null", "send:draft-1"), provider.draftCalls)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun autosaveQueuedDuringASendDoesNotRecreateTheSentDraft() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val gate = CompletableDeferred<Unit>()
            val base = AccountsProvider()
            val provider = object : AccountMailProvider by base {
                override suspend fun send(draft: Draft) = gate.await()
            }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            viewModel.performExclusive { viewModel.send(Draft("to@example.com", "Hi", "Body", null)) }
            advanceUntilIdle()
            viewModel.autosave(Draft("to@example.com", "Hi", "Body", null))
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.endedComposition)
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(base.draftCalls.isEmpty())
            assertNull(viewModel.uiState.value.draftStatus)
            assertEquals(EndedComposition("a", CompositionEnd.Sent), viewModel.uiState.value.endedComposition)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun contactSearchKeepsLocalSuggestionsWhenTheServerFails() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var offline = false
            val provider = object : AccountMailProvider by AccountsProvider() {
                override suspend fun searchContacts(query: String): List<Contact> =
                    if (offline) throw MailProviderException(MailFailure.Network) else listOf(Contact("Server", "a2@example.com"))
            }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            val local = Contact("a", "a@example.com")
            assertEquals(listOf(listOf(local), listOf(local, Contact("Server", "a2@example.com"))), viewModel.searchContacts("a@").toList())
            offline = true
            assertEquals(listOf(listOf(local)), viewModel.searchContacts("a@").toList())
            assertNull(viewModel.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun restoredDraftIdKeepsUpdatingThatDraftAndDiscardDeletesIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val provider = AccountsProvider()
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            viewModel.restoreDraft("saved-before-death")
            viewModel.autosave(Draft("", "Hi", "Body", null))
            advanceUntilIdle()
            assertEquals(listOf("save:saved-before-death"), provider.draftCalls)
            viewModel.perform { viewModel.discardDraft() }
            viewModel.autosave(Draft("", "Hi", "Body again", null))
            advanceUntilIdle()
            assertEquals(listOf("save:saved-before-death", "delete:saved-before-death"), provider.draftCalls)
            assertNull(viewModel.uiState.value.draftId)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun startupMarksRestoredAfterRestoreAccountBeforeRefreshCompletes() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val restoreGate = CompletableDeferred<Unit>()
            val refreshGate = CompletableDeferred<Unit>()
            val base = AccountsProvider()
            val provider = object : AccountMailProvider by base {
                override suspend fun restoreAccount(): String? {
                    restoreGate.await()
                    return base.restoreAccount()
                }
                override suspend fun sync(mailbox: MailboxState): MailboxState {
                    refreshGate.await()
                    return base.sync(mailbox)
                }
            }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            runCurrent()
            assertFalse(viewModel.uiState.value.restored)
            assertNull(viewModel.uiState.value.account)
            restoreGate.complete(Unit)
            runCurrent()
            assertTrue(viewModel.uiState.value.restored)
            assertEquals("a@example.com", viewModel.uiState.value.account)
            assertTrue(viewModel.uiState.value.busy)
            refreshGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.busy)

            val failing = object : AccountMailProvider by AccountsProvider() {
                override suspend fun restoreAccount(): String? = throw MailProviderException(MailFailure.Authentication)
            }
            val failedViewModel = MailboxViewModel(failing, testMailboxCache())
            advanceUntilIdle()
            assertTrue(failedViewModel.uiState.value.restored)
            assertNull(failedViewModel.uiState.value.account)
            assertEquals(MailFailure.Authentication, failedViewModel.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun inlineImagesListAttachmentsOnceAndServeOnlyMatchingImages() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var listings = 0
            val provider = object : AccountMailProvider by AccountsProvider() {
                override suspend fun loadAttachments(mail: Mail): List<MailAttachment> {
                    listings++
                    return listOf(MailAttachment("1", "logo.png", "image/png", contentId = "logo"), MailAttachment("2", "page.html", "text/html", contentId = "page"),
                        MailAttachment("3", "gone.png", "image/png", contentId = "gone"))
                }
                override suspend fun cacheAttachment(mail: Mail, attachment: MailAttachment): String =
                    if (attachment.id == "1") "/cache/logo.png" else throw MailProviderException(MailFailure.Network)
            }
            val viewModel = MailboxViewModel(provider, testMailboxCache())
            advanceUntilIdle()
            val mail = viewModel.mailbox.messages.single()
            assertEquals(listOf(InlineImage("/cache/logo.png", "image/png"), null, null, null),
                listOf("logo", "page", "gone", "unknown").map { viewModel.inlineImage(mail, it) })
            assertEquals(1, listings)
            assertNull(viewModel.uiState.value.failure)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun openedMessagesStayReadableOffline() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var failure: MailFailure? = null
            var version = 1
            val summaries = listOf("opened", "new").map { Mail(it, "Sender", "s@example.com", "Subject", "Preview") }
            fun provider() = object : AccountMailProvider by AccountsProvider() {
                override suspend fun sync(mailbox: MailboxState): MailboxState {
                    failure?.let { throw MailProviderException(it) }
                    return mailbox.withChanges(summaries) { false }.copy(loadedFolders = setOf(Folder.Inbox))
                }
                override suspend fun loadFolders() = emptyList<AccountFolder>()
                override suspend fun loadMessage(mail: Mail): Mail {
                    failure?.let { throw MailProviderException(it) }
                    return mail.copy(body = "Full $version", hasAttachments = true, opened = false)
                }
                override suspend fun loadAttachments(mail: Mail) = listOf(MailAttachment("1", "file.pdf", "application/pdf"))
            }
            val cache = testMailboxCache()
            val online = MailboxViewModel(provider(), cache)
            advanceUntilIdle()
            online.perform { online.readMessage(online.mailbox.messages.first { it.id == "opened" }) }
            advanceUntilIdle()

            // A new process without a connection starts from the cache.
            failure = MailFailure.Network
            val viewModel = MailboxViewModel(provider(), cache)
            advanceUntilIdle()
            fun mail(id: String) = viewModel.mailbox.messages.first { it.id == id }
            var ready = 0
            viewModel.perform { viewModel.readMessage("opened") { ready++ } }
            advanceUntilIdle()
            assertEquals(1, ready)
            assertEquals("Full 1", mail("opened").body)
            assertEquals(listOf("file.pdf"), mail("opened").attachments.map { it.name })
            assertEquals(setOf(messageKey("a", "opened")), viewModel.uiState.value.outdated)
            assertNull(viewModel.uiState.value.failure)

            viewModel.perform { viewModel.readMessage("new") { ready++ } }
            advanceUntilIdle()
            assertEquals(1, ready)
            assertEquals(MailFailure.NotDownloaded, viewModel.uiState.value.failure)

            // Other failures are still reported, next to the copy.
            failure = MailFailure.Authentication
            viewModel.perform { viewModel.readMessage(mail("opened")) }
            advanceUntilIdle()
            assertEquals(MailFailure.Authentication, viewModel.uiState.value.failure)

            failure = null
            version = 2
            viewModel.perform { viewModel.readMessage(mail("opened")) }
            advanceUntilIdle()
            assertEquals("Full 2", mail("opened").body)
            assertEquals("Full 2", cache.load("a")!!.messages.first { it.id == "opened" }.body)
            assertEquals(emptySet(), viewModel.uiState.value.outdated)
        } finally { Dispatchers.resetMain() }
    }

    private class AccountsProvider(override val kind: ProviderKind = ProviderKind.Outlook) : AccountMailProvider {
        var attachmentFailure: MailFailure? = null
        var saves = 0
        override val configured = true
        override var accounts = listOf(MailAccount("a", "a@example.com", kind), MailAccount("b", "b@example.com", kind))
        override var activeAccount: MailAccount? = accounts.first()
        override suspend fun restoreAccount(): String? = activeAccount?.address
        override suspend fun signIn(): String = activeAccount!!.address
        override suspend fun signOut() {
            accounts = accounts.filterNot { it.id == activeAccount?.id }
            activeAccount = accounts.firstOrNull()
        }
        override suspend fun selectAccount(id: String) { activeAccount = accounts.single { it.id == id } }
        override suspend fun loadMailbox() = MailboxState(
            messages = listOf(Mail("same-id", activeAccount!!.id, activeAccount!!.address, "Subject", "Body", unread = true)),
            loadedFolders = setOf(Folder.Inbox),
        )
        override suspend fun sync(mailbox: MailboxState) = loadMailbox()
        override suspend fun loadMore(mailbox: MailboxState, folder: Folder) = mailbox
        override suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?) =
            mailbox.withSearchResults(folder, query, listOf(Mail("hit-${cursor ?: 0}", "Hit", "hit@example.com", query, "Body", readOnly = cursor != null)),
                if (cursor == null) "1" else null)
        override suspend fun loadMessage(mail: Mail) = mail
        override suspend fun photo(address: String?): ByteArray? = null
        override suspend fun setRead(id: String, read: Boolean) = Unit
        override suspend fun setStarred(id: String, starred: Boolean) = Unit
        override suspend fun move(id: String, destination: Folder) = Unit
        override suspend fun send(draft: Draft) = Unit
        var downloadGate: CompletableDeferred<Unit>? = null
        val draftCalls = mutableListOf<String>()
        override val savesDrafts = true
        override suspend fun saveDraft(id: String?, draft: Draft): String {
            draftCalls += "save:$id"
            return id ?: "draft-${draftCalls.size}"
        }
        override suspend fun sendDraft(id: String, draft: Draft) { draftCalls += "send:$id" }
        var uploadFailure: MailFailure? = null
        override suspend fun sendWithAttachments(draftId: String?, draft: Draft, attachments: List<OutgoingAttachment>) {
            draftCalls += "upload:$draftId:${attachments.joinToString { it.name }}"
            uploadFailure?.let { throw MailProviderException(it) }
        }
        override suspend fun deleteDraft(id: String) { draftCalls += "delete:$id" }
        override suspend fun loadAttachments(mail: Mail): List<MailAttachment> = listOf(MailAttachment("file", "file.pdf", "application/pdf"))
        override suspend fun openAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) {
            onProgress(512)
            downloadGate?.await()
            attachmentFailure?.let { throw MailProviderException(it) }
        }
        override suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String, onProgress: (Long) -> Unit) { saves++ }
        override suspend fun shareAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) = Unit
    }
}
