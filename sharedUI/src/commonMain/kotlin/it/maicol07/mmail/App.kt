package it.maicol07.mmail

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalLayoutDirection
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun App(
    provider: MailProvider,
    cache: MailboxCache,
    renderingPreferences: RenderingPreferences = rememberRenderingPreferences(),
    notificationPreferences: NotificationPreferences = rememberNotificationPreferences(),
    platformNotificationActions: PlatformNotificationActions = rememberPlatformNotificationActions(),
    composerStorage: ComposerStorage = rememberComposerStorage(),
    /** A message to open, such as a tapped notification; consumed through [onOpenRequestHandled]. */
    openRequest: MessageTarget? = null,
    onOpenRequestHandled: () -> Unit = {},
    /** Called with the restored or changed account list, never with the transient empty list during startup. */
    onAccountsChanged: (List<MailAccount>) -> Unit = {},
    onSignedOut: (accountId: String, remaining: List<MailAccount>) -> Unit = { _, _ -> },
    onNotificationSettingsChanged: () -> Unit = {},
) {
    val container = remember(provider, cache) { koinApplication { modules(appModule(provider, cache)) } }
    DisposableEffect(container) { onDispose { container.close() } }
    KoinIsolatedContext(container) {
        val viewModel = koinViewModel<MailboxViewModel>(key = "mailbox:${provider.hashCode()}")
        val registry = koinInject<ProviderRegistry>()
        var addingAccount by remember { mutableStateOf(false) }
        val signIn: (ProviderKind, AccountCredentials?) -> Unit = { kind, credentials ->
            viewModel.performExclusive {
                viewModel.signIn(kind, credentials)
                addingAccount = false
            }
        }
        val state by viewModel.uiState.collectAsState()
        LaunchedEffect(state.accountId) { if (state.accountId != null) addingAccount = false }
        val backStack = rememberNavBackStack(Destination.Mailbox)
        val savedScreens = rememberSaveableStateHolder()
        val avatarLoader = rememberAvatarLoader(provider, state.accountId)
        val accountAvatarLoaders = if (!state.allAccounts) emptyMap() else state.accounts.associate { account ->
            key(account.id) { account.id to rememberAvatarLoader(provider, account.id) }
        }
        var knownAccounts by remember { mutableStateOf(emptySet<String>()) }
        LaunchedEffect(state.accounts) {
            val current = state.accounts.map { it.id }.toSet()
            (knownAccounts - current).forEach { savedScreens.removeState(it) }
            if (current.size < 2) savedScreens.removeState(ALL_ACCOUNTS)
            knownAccounts = current
        }
        LaunchedEffect(state.accounts, state.busy) { if (!state.busy) onAccountsChanged(state.accounts) }
        // Switch accounts first; the mailbox screen that shows the target account opens the message.
        LaunchedEffect(openRequest, state.viewId, state.busy) {
            val target = openRequest ?: return@LaunchedEffect
            if (state.busy || target.accountId in state.shownAccountIds) return@LaunchedEffect
            if (state.accounts.none { it.id == target.accountId }) onOpenRequestHandled()
            else viewModel.perform {
                try { viewModel.selectAccount(target.accountId) }
                finally { if (viewModel.uiState.value.accountId != target.accountId) onOpenRequestHandled() }
            }
        }
        LaunchedEffect(state.accountId, state.busy) {
            if (state.accountId == null && !state.busy) {
                while (backStack.size > 1) backStack.removeLast()
            }
        }
        AppTheme(isSystemInDarkTheme()) {
            if (addingAccount) AddAccountDialog(registry, state, onDismiss = { addingAccount = false },
                onDismissFailure = viewModel::dismissFailure, onSignIn = signIn)
            CompositionLocalProvider(
                LocalAvatarLoader provides avatarLoader,
                LocalAccountAvatarLoaders provides accountAvatarLoaders,
                LocalAvatarOptions provides renderingPreferences.options,
                LocalAccountFolders provides state.mailbox.folders,
            ) {
                val motionScheme = MaterialTheme.motionScheme
                val layoutDirection = LocalLayoutDirection.current
                NavDisplay(
                    backStack = backStack,
                    onBack = { if (backStack.size > 1) backStack.removeLast() },
                    transitionSpec = { expressiveSharedAxisX(motionScheme, layoutDirection, forward = true) },
                    popTransitionSpec = { expressiveSharedAxisX(motionScheme, layoutDirection, forward = false) },
                    predictivePopTransitionSpec = { edge -> expressivePredictivePop(motionScheme, edge) },
                    entryProvider = entryProvider {
                        entry(Destination.Mailbox) {
                            savedScreens.SaveableStateProvider(state.viewId ?: "signed-out") {
                                MailboxScreen(viewModel, renderingPreferences, composerStorage, onSettings = { backStack.add(Destination.Settings) },
                                    onAddAccount = if (registry.providers.isEmpty()) null else { { addingAccount = true } },
                                    registry = registry.takeIf { it.providers.isNotEmpty() },
                                    onSignIn = if (registry.providers.isEmpty()) null else signIn,
                                    openRequest = openRequest?.takeIf { it.accountId in state.shownAccountIds }, onOpenRequestHandled = onOpenRequestHandled)
                            }
                        }
                        for (destination in Destination.entries.filter { it != Destination.Mailbox }) {
                            entry(destination) {
                                SettingsScreen(
                                    destination = destination,
                                    preferences = renderingPreferences,
                                    notificationPreferences = notificationPreferences,
                                    platformNotificationActions = platformNotificationActions,
                                    composerStorage = composerStorage,
                                    state = state,
                                    registry = registry,
                                    onNavigate = { if (backStack.lastOrNull() == destination) backStack.add(it) },
                                    onBack = { if (backStack.lastOrNull() == destination && backStack.size > 1) backStack.removeLast() },
                                    onAccount = { id -> viewModel.perform { viewModel.manageAccount(id) } },
                                    onAddAccount = { addingAccount = true },
                                    onSignOut = {
                                        viewModel.performExclusive {
                                            val removed = viewModel.uiState.value.accountId
                                            viewModel.signOut()
                                            removed?.let(composerStorage::removeAccount)
                                            removed?.let { onSignedOut(it, viewModel.uiState.value.accounts) }
                                        }
                                    },
                                    onDismissFailure = viewModel::dismissFailure,
                                    onNotificationSettingsChanged = onNotificationSettingsChanged,
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}
