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
import it.maicol07.mmail.ui.navigation.AddAccountDestinations
import it.maicol07.mmail.ui.navigation.Destination
import it.maicol07.mmail.ui.theme.AppTheme
import it.maicol07.mmail.ui.views.mailbox.*
import it.maicol07.mmail.ui.views.onboarding.*
import it.maicol07.mmail.ui.views.settings.SettingsScreen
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
    /** False shows the offline copy without refreshing it, so [openRequest] does not wait for the whole mailbox. */
    refreshOnStart: Boolean = true,
    /** Called with the restored or changed account list, never with the transient empty list during startup. */
    onAccountsChanged: (List<MailAccount>) -> Unit = {},
    onSignedOut: (accountId: String, remaining: List<MailAccount>) -> Unit = { _, _ -> },
    onNotificationSettingsChanged: () -> Unit = {},
) {
    val container = remember(provider, cache) { koinApplication { modules(appModule(provider, cache, refreshOnStart)) } }
    DisposableEffect(container) { onDispose { container.close() } }
    KoinIsolatedContext(container) {
        val viewModel = koinViewModel<MailboxViewModel>(key = "mailbox:${provider.hashCode()}")
        val registry = koinInject<ProviderRegistry>()
        val signIn: (ProviderKind, AccountCredentials?) -> Unit = { kind, credentials ->
            viewModel.performExclusive { viewModel.signIn(kind, credentials) }
        }
        val state by viewModel.uiState.collectAsState()
        val backStack = rememberNavBackStack(Destination.Mailbox)
        // The add-account screens share the failure with the screen below, where it would look like a mailbox problem.
        val goBack: () -> Unit = {
            if (backStack.lastOrNull() in AddAccountDestinations) viewModel.dismissFailure()
            if (backStack.size > 1) backStack.removeLast()
        }
        val addAccount: () -> Unit = {
            viewModel.dismissFailure()
            if (backStack.lastOrNull() !in AddAccountDestinations) backStack.add(Destination.AddAccount)
        }
        LaunchedEffect(state.signedIn) {
            if (!state.signedIn) return@LaunchedEffect
            backStack.removeAll { it in AddAccountDestinations }
            viewModel.signInHandled()
        }
        val savedScreens = rememberSaveableStateHolder()
        val accountAvatarLoaders = state.accounts.associate { account ->
            key(account.id) { account.id to rememberAvatarLoader(provider, account.id) }
        }
        // Reuse the account's loader, or switching accounts drops the pictures already loaded.
        val avatarLoader = accountAvatarLoaders[state.accountId] ?: rememberAvatarLoader(provider, state.accountId)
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
                backStack.removeAll { it != Destination.Mailbox && it !in AddAccountDestinations }
            }
        }
        AppTheme(isSystemInDarkTheme()) {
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
                    onBack = goBack,
                    transitionSpec = { expressiveSharedAxisX(motionScheme, layoutDirection, forward = true) },
                    popTransitionSpec = { expressiveSharedAxisX(motionScheme, layoutDirection, forward = false) },
                    predictivePopTransitionSpec = { edge -> expressivePredictivePop(motionScheme, edge) },
                    entryProvider = entryProvider {
                        entry(Destination.Mailbox) {
                            val shownViews = remember { ShownViews() }
                            savedScreens.SaveableStateProvider(state.viewId ?: "signed-out") {
                                MailboxScreen(viewModel, renderingPreferences, composerStorage, onSettings = { backStack.add(Destination.Settings) },
                                    onAddAccount = if (registry.providers.isEmpty()) null else addAccount,
                                    registry = registry.takeIf { it.providers.isNotEmpty() },
                                    shownViews = shownViews,
                                    openRequest = openRequest?.takeIf { it.accountId in state.shownAccountIds }, onOpenRequestHandled = onOpenRequestHandled)
                            }
                        }
                        entry(Destination.AddAccount) {
                            ChooseProviderScreen(registry, state, onBack = { if (backStack.lastOrNull() == Destination.AddAccount) goBack() }, viewModel::dismissFailure) { kind ->
                                val details = when (kind) {
                                    ProviderKind.ExchangeActiveSync -> Destination.AddEasAccount
                                    ProviderKind.Imap -> Destination.AddImapAccount
                                    ProviderKind.Outlook, ProviderKind.Google -> null
                                }
                                if (details == null) signIn(kind, null) else if (backStack.lastOrNull() == Destination.AddAccount) {
                                    viewModel.dismissFailure()
                                    backStack.add(details)
                                }
                            }
                        }
                        entry(Destination.AddEasAccount) {
                            EasAccountScreen(registry.provider(ProviderKind.ExchangeActiveSync), state,
                                onBack = { if (backStack.lastOrNull() == Destination.AddEasAccount) goBack() }, viewModel::dismissFailure) { signIn(ProviderKind.ExchangeActiveSync, it) }
                        }
                        entry(Destination.AddImapAccount) {
                            ImapAccountScreen(state, onBack = { if (backStack.lastOrNull() == Destination.AddImapAccount) goBack() }, viewModel::dismissFailure) { signIn(ProviderKind.Imap, it) }
                        }
                        for (destination in Destination.entries.filter { it != Destination.Mailbox && it !in AddAccountDestinations }) {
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
                                    onAddAccount = addAccount,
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
