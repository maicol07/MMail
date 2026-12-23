package it.maicol07.mmail.data

import it.maicol07.mmail.ui.views.mailbox.CompositionEnd
import it.maicol07.mmail.ui.views.mailbox.EndedComposition
import it.maicol07.mmail.ui.views.mailbox.MailboxViewModel
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AllAccountsTest {
    private val outlook = RecordingProvider(ProviderKind.Outlook)
    private val google = RecordingProvider(ProviderKind.Google)
    private var saved: String? = ALL_ACCOUNTS
    private val calls get() = outlook.calls + google.calls

    private fun viewModel(cache: MailboxCache = testMailboxCache()) =
        MailboxViewModel(CombinedMailProvider(ProviderRegistry(listOf(outlook, google)), { saved }, { saved = it }), cache)

    private fun mainTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try { body() } finally { Dispatchers.resetMain() }
    }

    @Test fun restoresTheViewAndRefreshesEveryAccount() = mainTest {
        val viewModel = viewModel()
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertTrue(state.allAccounts)
        assertEquals(setOf("Outlook:a", "Google:a"), state.mailboxes.keys)
        assertEquals(listOf("sync:Outlook", "sync:Google"), calls)
        assertEquals(ALL_ACCOUNTS, saved)
        viewModel.perform { viewModel.selectAccount("Google:a") }
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.allAccounts)
        assertEquals("Google:a", saved)
        viewModel.perform { viewModel.selectAllAccounts() }
        advanceUntilIdle()
        assertEquals(ALL_ACCOUNTS, viewModel.uiState.value.viewId)
        assertEquals(ALL_ACCOUNTS, saved)
        assertEquals(2, calls.size)
    }

    @Test fun actionsChangeOnlyTheOwningAccountWhenIdsCollide() = mainTest {
        val cache = testMailboxCache()
        val viewModel = viewModel(cache)
        advanceUntilIdle()
        val untouched = viewModel.uiState.value.mailboxes.getValue("Outlook:a")
        outlook.calls.clear(); google.calls.clear()
        val mail = viewModel.uiState.value.mailboxes.getValue("Google:a").messages.single()
        viewModel.perform { viewModel.onAccount("Google:a") { viewModel.setRead("same-id", true) } }
        viewModel.perform { viewModel.onAccount("Google:a") { viewModel.toggleStar("same-id") } }
        viewModel.perform { viewModel.onAccount("Google:a") { viewModel.move("same-id", Folder.Archive) } }
        viewModel.perform { viewModel.onAccount("Google:a") { viewModel.openAttachments(mail) } }
        advanceUntilIdle()
        assertTrue(outlook.calls.isEmpty())
        assertEquals(listOf("read", "star", "move", "attachments"), google.calls)
        assertEquals("Google:a", viewModel.uiState.value.attachmentsAccountId)
        assertSame(untouched, viewModel.uiState.value.mailboxes["Outlook:a"])
        assertEquals(Folder.Archive, cache.load("Google:a")?.messages?.single()?.folder)
        assertEquals(Folder.Inbox, cache.load("Outlook:a")?.messages?.single()?.folder)
        // The default sender and the saved choice do not follow the last action.
        assertEquals("Outlook:a", viewModel.uiState.value.accountId)
        assertEquals("Outlook:a", (viewModel.provider as CombinedMailProvider).activeAccount?.id)
        assertEquals(ALL_ACCOUNTS, saved)
    }

    @Test fun anOfflineAccountReportsItsErrorWithoutBlockingTheOthers() = mainTest {
        outlook.failure = MailFailure.Network
        val viewModel = viewModel()
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertEquals(mapOf("Outlook:a" to MailFailure.Network), state.accountFailures)
        assertEquals(setOf("Outlook:a"), state.stalled)
        assertNull(state.failure)
        assertEquals(1, state.mailboxes.getValue("Google:a").messages.size)
        viewModel.dismissAccountFailure("Outlook:a")
        assertEquals(setOf("Outlook:a"), viewModel.uiState.value.stalled)
        outlook.failure = null
        viewModel.performOnEach(state.shownAccountIds) { viewModel.refresh() }
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.stalled.isEmpty())
    }

    @Test fun userActionsRunBetweenTwoAccountRefreshes() = mainTest {
        val viewModel = viewModel()
        advanceUntilIdle()
        outlook.calls.clear(); google.calls.clear()
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        viewModel.performOnEach(listOf("Outlook:a", "Google:a")) { order += it; gate.await() }
        viewModel.perform { order += "action" }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Outlook:a", "action", "Google:a"), order)
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test fun repliesAndDraftsUseTheReceivingAccount() = mainTest {
        val viewModel = viewModel()
        advanceUntilIdle()
        outlook.calls.clear(); google.calls.clear()
        val reply = Draft("to@example.com", "Re: Hi", "Body", DraftSource("same-id", DraftKind.Reply))
        viewModel.newDraft()
        viewModel.autosave(reply, "Google:a")
        advanceUntilIdle()
        assertEquals(listOf(listOf("a2@example.com")), viewModel.searchContacts("a2", "Google:a").toList().filter { it.isNotEmpty() }.map { found -> found.map { it.address } })
        viewModel.performExclusive { viewModel.onAccount("Google:a") { viewModel.send(reply) } }
        advanceUntilIdle()
        assertTrue(outlook.calls.isEmpty())
        assertEquals(listOf("save:null", "contacts", "send:draft"), google.calls)
        assertEquals(EndedComposition(ALL_ACCOUNTS, CompositionEnd.Sent), viewModel.uiState.value.endedComposition)
    }

    @Test fun eachViewKeepsItsOwnServerDraft() = mainTest {
        val viewModel = viewModel()
        advanceUntilIdle()
        viewModel.restoreDraft("from-all", "Google:a")
        viewModel.perform { viewModel.selectAccount("Google:a") }
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.draftId)
        viewModel.restoreDraft("from-single")
        viewModel.autosave(Draft(subject = "Single"))
        advanceUntilIdle()
        assertTrue("save:from-single" in google.calls)
        viewModel.perform { viewModel.selectAllAccounts() }
        advanceUntilIdle()
        assertEquals("from-all", viewModel.uiState.value.draftId)
    }

    @Test fun addingAndRemovingAccountsUpdatesTheView() = mainTest {
        val viewModel = viewModel()
        advanceUntilIdle()
        google.accounts += MailAccount("b", "b@google.example", ProviderKind.Google)
        viewModel.perform { viewModel.signIn(ProviderKind.Google, null) }
        advanceUntilIdle()
        assertEquals(listOf("Outlook:a", "Google:a", "Google:b"), viewModel.uiState.value.shownAccountIds)
        assertEquals(setOf("Outlook:a", "Google:a", "Google:b"), viewModel.uiState.value.mailboxes.keys)
        assertEquals(ALL_ACCOUNTS, saved)
        viewModel.perform { viewModel.manageAccount("Google:b"); viewModel.signOut() }
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.allAccounts)
        assertEquals(setOf("Outlook:a", "Google:a"), viewModel.uiState.value.mailboxes.keys)
        viewModel.perform { viewModel.manageAccount("Google:a"); viewModel.signOut() }
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.allAccounts)
        assertEquals("Outlook:a", viewModel.uiState.value.viewId)
        assertEquals("Outlook:a", saved)
    }

    private class RecordingProvider(override val kind: ProviderKind) : AccountMailProvider {
        val calls = mutableListOf<String>()
        var failure: MailFailure? = null
        override val configured = true
        override var accounts = listOf(MailAccount("a", "a@${kind.name.lowercase()}.example", kind))
        override var activeAccount: MailAccount? = accounts.first()
        override suspend fun restoreAccount(): String? = activeAccount?.address
        override suspend fun signIn(): String { activeAccount = accounts.last(); return activeAccount!!.address }
        override suspend fun signOut() { accounts = accounts - activeAccount!!; activeAccount = accounts.firstOrNull() }
        override suspend fun selectAccount(id: String) { activeAccount = accounts.single { it.id == id } }
        override suspend fun loadMailbox() = MailboxState(
            listOf(Mail("same-id", kind.name, "sender@example.com", "Subject", "Body", unread = true)), loadedFolders = setOf(Folder.Inbox),
        )
        override suspend fun sync(mailbox: MailboxState): MailboxState {
            failure?.let { throw MailProviderException(it) }
            calls += "sync:$kind"
            return loadMailbox()
        }
        override suspend fun loadMore(mailbox: MailboxState, folder: Folder) = mailbox
        override suspend fun search(mailbox: MailboxState, folder: Folder, query: String, cursor: String?) = mailbox
        override suspend fun searchContacts(query: String): List<Contact> { calls += "contacts"; return listOf(Contact("", "a2@example.com")) }
        override suspend fun loadMessage(mail: Mail) = mail
        override suspend fun photo(address: String?): ByteArray? = null
        override suspend fun setRead(id: String, read: Boolean) { calls += "read" }
        override suspend fun setStarred(id: String, starred: Boolean) { calls += "star" }
        override suspend fun move(id: String, destination: Folder) { calls += "move" }
        override suspend fun send(draft: Draft) { calls += "send" }
        override val savesDrafts = true
        override suspend fun saveDraft(id: String?, draft: Draft): String { calls += "save:$id"; return id ?: "draft" }
        override suspend fun sendDraft(id: String, draft: Draft) { calls += "send:$id" }
        override suspend fun loadAttachments(mail: Mail): List<MailAttachment> { calls += "attachments"; return emptyList() }
        override suspend fun openAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) = Unit
        override suspend fun saveAttachment(mail: Mail, attachment: MailAttachment, destination: String, onProgress: (Long) -> Unit) = Unit
        override suspend fun shareAttachment(mail: Mail, attachment: MailAttachment, onProgress: (Long) -> Unit) = Unit
    }
}
