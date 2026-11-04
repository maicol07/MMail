package it.maicol07.mmail.data

import it.maicol07.mmail.ui.views.mailbox.MailboxViewModel
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxViewModelTest {
    @Test
    fun isolatesIdenticalAccountAndMessageIdsAcrossProviders() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val outlook = AccountsProvider()
            val google = AccountsProvider(ProviderKind.Google)
            val combined = CombinedMailProvider(ProviderRegistry(listOf(outlook, google)), { "Google:a" }, {})
            val viewModel = MailboxViewModel(combined)
            advanceUntilIdle()
            assertEquals("Google:a", viewModel.uiState.value.accountId)
            viewModel.mailbox = viewModel.mailbox.markRead("same-id")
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
            val viewModel = MailboxViewModel(provider)
            advanceUntilIdle()
            assertEquals("a", viewModel.uiState.value.accountId)
            assertEquals("a", viewModel.mailbox.messages.single().sender)
            viewModel.mailbox = viewModel.mailbox.markRead("same-id")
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
    fun serializesOperationsAndSurfacesFailuresWithoutChangingMailbox() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val viewModel = MailboxViewModel(AccountsProvider())
            advanceUntilIdle()
            val previous = viewModel.mailbox
            var secondOperation = false
            viewModel.perform { throw MailProviderException(MailFailure.Network) }
            viewModel.perform { secondOperation = true }
            advanceUntilIdle()
            assertFalse(secondOperation)
            assertEquals(previous, viewModel.mailbox)
            assertEquals(MailFailure.Network, viewModel.uiState.value.failure)
            assertFalse(viewModel.uiState.value.busy)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class AccountsProvider(override val kind: ProviderKind = ProviderKind.Outlook) : AccountMailProvider {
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
            messages = listOf(Mail("same-id", activeAccount!!.id, activeAccount!!.address, "Subject", "Body", "Now", unread = true)),
            loadedFolders = setOf(Folder.Inbox),
        )
        override suspend fun loadMore(mailbox: MailboxState, folder: Folder) = mailbox
        override suspend fun loadMessage(mail: Mail) = mail
        override suspend fun photo(address: String?): ByteArray? = null
        override suspend fun markRead(id: String) = Unit
        override suspend fun setStarred(id: String, starred: Boolean) = Unit
        override suspend fun move(id: String, destination: Folder) = Unit
        override suspend fun send(recipient: String, subject: String, body: String, replyTo: String?) = Unit
        override fun openAttachments(mail: Mail) = Unit
    }
}
