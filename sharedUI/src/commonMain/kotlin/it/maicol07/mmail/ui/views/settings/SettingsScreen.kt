package it.maicol07.mmail.ui.views.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.PlatformBackHandler
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.ErrorCard
import it.maicol07.mmail.ui.components.HtmlEditor
import it.maicol07.mmail.ui.components.HtmlEditorState
import it.maicol07.mmail.ui.components.HtmlEditorToolbar
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.WithAccountAvatars
import it.maicol07.mmail.ui.components.label
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedColors
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import it.maicol07.mmail.ui.navigation.Destination
import it.maicol07.mmail.ui.views.mailbox.MailboxUiState
import it.maicol07.mmail.ui.views.mailbox.RenderingOptionsControls
import it.maicol07.mmail.ui.views.mailbox.RenderingSwitch
import it.maicol07.mmail.ui.views.mailbox.title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    destination: Destination,
    preferences: RenderingPreferences,
    notificationPreferences: NotificationPreferences,
    platformNotificationActions: PlatformNotificationActions,
    composerStorage: ComposerStorage,
    state: MailboxUiState,
    registry: ProviderRegistry,
    onNavigate: (Destination) -> Unit,
    onBack: () -> Unit,
    onAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onSignOut: () -> Unit,
    onDismissFailure: () -> Unit,
    onNotificationSettingsChanged: () -> Unit,
) {
    PlatformBackHandler(true, onBack)
    val title = stringResource(when (destination) {
        Destination.Content -> Res.string.content_options
        Destination.SwipeActions -> Res.string.swipe_actions
        Destination.SenderPictures -> Res.string.sender_pictures
        Destination.Notifications -> Res.string.notifications
        Destination.Accounts -> Res.string.accounts
        Destination.Signature -> Res.string.signature
        else -> Res.string.settings
    })
    Scaffold(
        modifier = Modifier.semantics { paneTitle = title },
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(title = { Text(title, Modifier.semantics { heading() }) }, navigationIcon = {
                MailAction(Icons.ArrowBackW500Rounded, stringResource(Res.string.navigate_back), onBack)
            })
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (destination) {
                Destination.Settings -> {
                    SettingsSectionHeader(Res.string.settings_app)
                    SegmentedListLayout {
                        SettingsLink(Res.string.notifications, Res.string.notifications_description, Icons.NotificationsW500Rounded, 0, 5) { onNavigate(Destination.Notifications) }
                        SettingsLink(Res.string.content_options, Res.string.content_options_description, Icons.SecurityW500Rounded, 1, 5) { onNavigate(Destination.Content) }
                        SettingsLink(Res.string.swipe_actions, Res.string.swipe_actions_description, Icons.SwipeW500Rounded, 2, 5) { onNavigate(Destination.SwipeActions) }
                        SettingsLink(Res.string.sender_pictures, Res.string.sender_pictures_description, Icons.ImageW500Rounded, 3, 5) { onNavigate(Destination.SenderPictures) }
                        RenderingSwitch(Res.string.conversations, Res.string.conversations_description, preferences.options.conversations, 4, 5) {
                            preferences.update(preferences.options.copy(conversations = it))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SettingsSectionHeader(Res.string.accounts)
                    SegmentedListLayout {
                        SettingsLink(Res.string.manage_accounts, Res.string.accounts_description, Icons.PersonW500Rounded, 0, 1) { onNavigate(Destination.Accounts) }
                    }
                }
                Destination.Notifications -> {
                    NotificationSettingsContent(
                        preferences = notificationPreferences,
                        platformActions = platformNotificationActions,
                        accounts = state.accounts,
                        onSettingsChanged = onNotificationSettingsChanged,
                    )
                }
                Destination.Content -> {
                    Text(
                        stringResource(Res.string.rendering_defaults),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    RenderingOptionsControls(preferences.options, preferences::update)
                    SettingsSectionHeader(Res.string.composing)
                    SegmentedListLayout {
                        RenderingSwitch(Res.string.html_composer, Res.string.html_composer_description, preferences.options.htmlComposer, 0, 1) {
                            preferences.update(preferences.options.copy(htmlComposer = it))
                        }
                    }
                }
                Destination.SwipeActions -> {
                    val options = preferences.options
                    SwipeActionPicker(Res.string.swipe_right, options.swipeRight) { preferences.update(options.copy(swipeRight = it)) }
                    SwipeActionPicker(Res.string.swipe_left, options.swipeLeft) { preferences.update(options.copy(swipeLeft = it)) }
                }
                Destination.SenderPictures -> {
                    val options = preferences.options
                    SegmentedListLayout {
                        RenderingSwitch(Res.string.sender_pictures_toggle, Res.string.sender_pictures_toggle_description, options.senderPictures, 0, 1) {
                            preferences.update(options.copy(senderPictures = it))
                        }
                    }
                    AnimatedVisibility(
                        visible = options.senderPictures,
                        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Spacer(Modifier.height(4.dp))
                            SettingsSectionHeader(Res.string.sender_pictures_sources)
                            SegmentedListLayout {
                                RenderingSwitch(Res.string.directory_pictures, Res.string.directory_pictures_description, options.directoryPictures, 0, 3) {
                                    preferences.update(options.copy(directoryPictures = it))
                                }
                                RenderingSwitch(Res.string.gravatar, Res.string.gravatar_description, options.gravatar, 1, 3) {
                                    preferences.update(options.copy(gravatar = it))
                                }
                                RenderingSwitch(Res.string.favicons, Res.string.favicons_description, options.favicons, 2, 3) {
                                    preferences.update(options.copy(favicons = it))
                                }
                            }
                        }
                    }
                }
                Destination.Accounts -> {
                    SegmentedListLayout {
                        state.accounts.forEachIndexed { index, account ->
                            ListItem(
                                selected = account.id == state.accountId,
                                onClick = { onAccount(account.id) }, enabled = !state.busy,
                                supportingContent = { Text(stringResource(account.provider.label)) },
                                leadingContent = { WithAccountAvatars(account.id) { SenderAvatar(account.address, 0, address = account.address, owner = true) } },
                                trailingContent = { RadioButton(account.id == state.accountId, onClick = null, enabled = !state.busy) },
                                shapes = ListItemDefaults.expressiveSegmentedShapes(index, state.accounts.size),
                                colors = ListItemDefaults.expressiveSegmentedColors(),
                            ) { Text(account.address) }
                        }
                    }
                    if (state.account != null) SegmentedListLayout {
                        SettingsLink(Res.string.signature, Res.string.signature_description, Icons.EditW500Rounded, 0, 1) { onNavigate(Destination.Signature) }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onAddAccount, enabled = !state.busy && registry.providers.any { it.configured },
                            shapes = ButtonDefaults.shapes(),
                        ) { Text(stringResource(Res.string.add_account)) }
                        if (state.account != null) TextButton(onClick = onSignOut, enabled = !state.busy, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(Res.string.sign_out), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.failure?.let { ErrorCard(stringResource(it.title), onDismissFailure) }
                }
                Destination.Signature -> state.accountId?.let { SignatureSettings(it, state.account.orEmpty(), composerStorage) }
                Destination.Mailbox, Destination.AddAccount, Destination.AddEasAccount, Destination.AddImapAccount -> Unit
            }
        }
    }
}

@Composable
private fun SignatureSettings(accountId: String, address: String, storage: ComposerStorage) {
    val editor = remember { HtmlEditorState() }
    Text(
        stringResource(Res.string.signature_notice, address),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
    HtmlEditorToolbar(editor, enabled = true)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        HtmlEditor(
            storage.signature(accountId),
            // Without text or images only empty markup is left.
            onChange = { html, text -> storage.updateSignature(accountId, if (text.isBlank() && "<img" !in html) "" else html) },
            state = editor, placeholder = stringResource(Res.string.signature), images = true, enabled = true, onFocus = {}, modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SwipeActionPicker(title: StringResource, current: SwipeAction, onSelect: (SwipeAction) -> Unit) {
    SettingsSectionHeader(title)
    SegmentedListLayout {
        SwipeAction.entries.forEachIndexed { index, action ->
            ListItem(
                selected = action == current,
                onClick = { onSelect(action) },
                trailingContent = { RadioButton(selected = action == current, onClick = null) },
                shapes = ListItemDefaults.expressiveSegmentedShapes(index, SwipeAction.entries.size),
                colors = ListItemDefaults.expressiveSegmentedColors(),
            ) {
                Text(stringResource(when (action) {
                    SwipeAction.None -> Res.string.swipe_none
                    SwipeAction.Archive -> Res.string.archive_action
                    SwipeAction.Delete -> Res.string.delete_action
                    SwipeAction.ToggleRead -> Res.string.swipe_toggle_read
                    SwipeAction.ToggleStar -> Res.string.swipe_toggle_star
                }))
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: StringResource) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() }.padding(start = 8.dp),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsLink(title: StringResource, description: StringResource, icon: ImageVector, index: Int, count: Int, onClick: () -> Unit) {
    ListItem(
        onClick = onClick, supportingContent = { Text(stringResource(description)) },
        leadingContent = {
            Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
                Icon(icon, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        },
        trailingContent = { Icon(Icons.ChevronRightW500Rounded, null) },
        shapes = ListItemDefaults.expressiveSegmentedShapes(index, count),
        colors = ListItemDefaults.expressiveSegmentedColors(),
    ) { Text(stringResource(title)) }
}
