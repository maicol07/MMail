package it.maicol07.mmail

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import it.maicol07.mmail.data.*
import it.maicol07.mmail.di.appModule
import it.maicol07.mmail.ui.components.*
import it.maicol07.mmail.ui.navigation.Destination
import it.maicol07.mmail.ui.theme.AppTheme
import it.maicol07.mmail.ui.views.mailbox.*
import it.maicol07.mmail.ui.views.settings.SettingsScreen
import it.maicol07.mmail.ui.views.settings.AddAccountDialog
import org.koin.compose.KoinIsolatedContext
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.dsl.koinApplication

@Composable
fun App(provider: MailProvider, cache: MailboxCache, renderingPreferences: RenderingPreferences = rememberRenderingPreferences()) {
    val container = remember(provider, cache) { koinApplication { modules(appModule(provider, cache)) } }
    DisposableEffect(container) { onDispose { container.close() } }
    KoinIsolatedContext(container) {
        val viewModel = koinViewModel<MailboxViewModel>(key = "mailbox:${provider.hashCode()}")
        val registry = koinInject<ProviderRegistry>()
        var addingAccount by remember { mutableStateOf(false) }
        val state by viewModel.uiState.collectAsState()
        LaunchedEffect(state.accountId) { if (state.accountId != null) addingAccount = false }
        val backStack = rememberNavBackStack(Destination.Mailbox)
        val savedScreens = rememberSaveableStateHolder()
        val avatarLoader = rememberAvatarLoader(provider, state.accountId)
        var knownAccounts by remember { mutableStateOf(emptySet<String>()) }
        LaunchedEffect(state.accounts) {
            val current = state.accounts.map { it.id }.toSet()
            (knownAccounts - current).forEach { savedScreens.removeState(it) }
            knownAccounts = current
        }
        LaunchedEffect(state.accountId, state.busy) {
            if (state.accountId == null && !state.busy) {
                while (backStack.size > 1) backStack.removeLast()
            }
        }
        AppTheme(isSystemInDarkTheme()) {
            if (addingAccount) AddAccountDialog(registry, state, onDismiss = { addingAccount = false }) { kind, credentials ->
                viewModel.performExclusive {
                    viewModel.signIn(kind, credentials)
                    addingAccount = false
                }
            }
            CompositionLocalProvider(
                LocalAvatarLoader provides avatarLoader,
                LocalAvatarOptions provides renderingPreferences.options,
                LocalAccountFolders provides state.mailbox.folders,
            ) {
                NavDisplay(
                    backStack = backStack,
                    onBack = { if (backStack.size > 1) backStack.removeLast() },
                    entryProvider = entryProvider {
                        entry(Destination.Mailbox) {
                            savedScreens.SaveableStateProvider(state.accountId ?: "signed-out") {
                                MailboxScreen(viewModel, renderingPreferences, onSettings = { backStack.add(Destination.Settings) },
                                    onAddAccount = if (registry.providers.isEmpty()) null else { { addingAccount = true } })
                            }
                        }
                        for (destination in Destination.entries.filter { it != Destination.Mailbox }) {
                            entry(destination) {
                                SettingsScreen(destination, renderingPreferences, state, registry,
                                    onNavigate = { backStack.add(it) },
                                    onBack = { if (backStack.size > 1) backStack.removeLast() },
                                    onAccount = { id -> viewModel.perform { viewModel.selectAccount(id) } },
                                    onAddAccount = { addingAccount = true },
                                    onSignOut = { viewModel.performExclusive { viewModel.signOut() } })
                            }
                        }
                    },
                )
            }
        }
    }
}
