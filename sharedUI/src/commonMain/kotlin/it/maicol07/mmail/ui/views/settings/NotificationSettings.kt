package it.maicol07.mmail.ui.views.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.WithAccountAvatars
import it.maicol07.mmail.ui.components.label
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedColors
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import it.maicol07.mmail.ui.views.mailbox.RenderingSwitch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun NotificationSettingsContent(
    preferences: NotificationPreferences,
    platformActions: PlatformNotificationActions,
    accounts: List<MailAccount>,
    onSettingsChanged: () -> Unit,
) {
    val options = preferences.options
    val pushStates by PushConnectionRegistry.states.collectAsState()
    val pushState = pushStates.combined()

    fun applyUpdate(updated: NotificationOptions) {
        preferences.update(updated)
        onSettingsChanged()
    }

    if (options.enabled && options.instantEnabled) {
        PushStatusBanner(pushState)
    }
    NotificationSwitches(options, ::applyUpdate)
    SyncSection(options, ::applyUpdate)
    QuickActionsSection(options, ::applyUpdate)
    RelaySection(options, ::applyUpdate)
    if (options.enabled && accounts.isNotEmpty()) {
        AccountsSection(options, accounts, platformActions, ::applyUpdate)
    }
    SystemSection(platformActions)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NotificationSwitches(options: NotificationOptions, onUpdate: (NotificationOptions) -> Unit) {
    SegmentedListLayout {
        RenderingSwitch(
            Res.string.notifications_enable,
            Res.string.notifications_enable_description,
            options.enabled,
            0,
            if (options.enabled) 3 else 1,
        ) { enabled ->
            onUpdate(options.copy(enabled = enabled))
        }
        if (options.enabled) {
            RenderingSwitch(
                Res.string.instant_notifications,
                Res.string.instant_notifications_description,
                options.instantEnabled,
                1,
                3,
            ) { instant ->
                val interval = when {
                    instant -> SyncInterval.Instant
                    options.syncInterval == SyncInterval.Instant -> SyncInterval.Minutes15
                    else -> options.syncInterval
                }
                onUpdate(options.copy(instantEnabled = instant, syncInterval = interval))
            }
            RenderingSwitch(
                Res.string.show_body_preview,
                Res.string.show_body_preview_description,
                options.showBodyPreview,
                2,
                3,
            ) { preview ->
                onUpdate(options.copy(showBodyPreview = preview))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SyncSection(options: NotificationOptions, onUpdate: (NotificationOptions) -> Unit) {
    Spacer(Modifier.height(4.dp))
    SettingsSectionHeader(Res.string.sync_section)
    SegmentedListLayout {
        val intervals = SyncInterval.entries
        intervals.forEachIndexed { index, interval ->
            val selected = options.syncInterval == interval
            ListItem(
                selected = selected,
                onClick = {
                    onUpdate(
                        options.copy(
                            syncInterval = interval,
                            instantEnabled = interval == SyncInterval.Instant,
                        ),
                    )
                },
                trailingContent = { RadioButton(selected = selected, onClick = null) },
                shapes = ListItemDefaults.expressiveSegmentedShapes(index, intervals.size),
                colors = ListItemDefaults.expressiveSegmentedColors(),
            ) { Text(stringResource(interval.labelRes)) }
        }
    }

    SegmentedListLayout {
        RenderingSwitch(
            Res.string.sync_wifi_only,
            Res.string.sync_wifi_only_description,
            options.wifiOnly,
            0,
            1,
        ) { wifiOnly ->
            onUpdate(options.copy(wifiOnly = wifiOnly))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun QuickActionsSection(options: NotificationOptions, onUpdate: (NotificationOptions) -> Unit) {
    AnimatedVisibility(
        visible = options.enabled,
        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(Res.string.notification_actions_section)
            SettingsDescription(stringResource(Res.string.notification_actions_description, MaxNotificationActions))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 4.dp),
            ) {
                for (action in NotificationQuickAction.entries) {
                    val selected = action in options.quickActions
                    FilterChip(
                        selected = selected,
                        enabled = selected || options.quickActions.size < MaxNotificationActions,
                        onClick = {
                            val updated = if (selected) options.quickActions - action else options.quickActions + action
                            onUpdate(options.copy(quickActions = updated))
                        },
                        label = { Text(stringResource(action.labelRes)) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.CheckW500Rounded, null, Modifier.size(FilterChipDefaults.IconSize)) }
                        } else null,
                    )
                }
            }
            if (options.quickActions.size > 1) {
                QuickActionOrder(options.quickActions) { onUpdate(options.copy(quickActions = it)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun RelaySection(options: NotificationOptions, onUpdate: (NotificationOptions) -> Unit) {
    AnimatedVisibility(
        visible = options.enabled && options.instantEnabled,
        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
        exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
    ) {
        var relayUrl by remember(options.relayUrl) { mutableStateOf(options.relayUrl) }
        var relayToken by remember(options.relayToken) { mutableStateOf(options.relayToken) }
        var gmailTopic by remember(options.gmailPubSubTopic) { mutableStateOf(options.gmailPubSubTopic) }
        val dirty = relayUrl.trim() != options.relayUrl ||
            relayToken.trim() != options.relayToken ||
            gmailTopic.trim() != options.gmailPubSubTopic

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(Res.string.relay_section)
            SettingsDescription(stringResource(Res.string.relay_description))
            OutlinedTextField(
                value = relayUrl,
                onValueChange = { relayUrl = it },
                label = { Text(stringResource(Res.string.relay_url)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = relayToken,
                onValueChange = { relayToken = it },
                label = { Text(stringResource(Res.string.relay_token)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = gmailTopic,
                onValueChange = { gmailTopic = it },
                label = { Text(stringResource(Res.string.gmail_pubsub_topic)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    onUpdate(
                        options.copy(
                            relayUrl = relayUrl.trim(),
                            relayToken = relayToken.trim(),
                            gmailPubSubTopic = gmailTopic.trim(),
                        ),
                    )
                },
                enabled = dirty,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(Res.string.relay_save))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun AccountsSection(
    options: NotificationOptions,
    accounts: List<MailAccount>,
    platformActions: PlatformNotificationActions,
    onUpdate: (NotificationOptions) -> Unit,
) {
    Spacer(Modifier.height(4.dp))
    SettingsSectionHeader(Res.string.notifications_accounts_section)
    SegmentedListLayout {
        accounts.forEachIndexed { index, account ->
            val accountPrefs = options.forAccount(account.id)
            ListItem(
                checked = accountPrefs.enabled,
                onCheckedChange = { onUpdate(options.withAccount(account.id, accountPrefs.copy(enabled = it))) },
                modifier = Modifier.semantics { role = Role.Switch },
                leadingContent = {
                    WithAccountAvatars(account.id) { SenderAvatar(account.address, index, address = account.address, owner = true) }
                },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(account.provider.label))
                        if (accountPrefs.enabled) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (options.instantEnabled) {
                                    FilterChip(
                                        selected = accountPrefs.instantEnabled,
                                        onClick = {
                                            onUpdate(
                                                options.withAccount(
                                                    account.id,
                                                    accountPrefs.copy(instantEnabled = !accountPrefs.instantEnabled),
                                                ),
                                            )
                                        },
                                        label = { Text(stringResource(Res.string.account_instant_toggle)) },
                                        leadingIcon = {
                                            Icon(Icons.BoltW500Rounded, null, Modifier.size(FilterChipDefaults.IconSize))
                                        },
                                    )
                                }
                                AssistChip(
                                    onClick = { platformActions.openAccountChannelSettings(account) },
                                    label = { Text(stringResource(Res.string.account_channel_settings)) },
                                    leadingIcon = {
                                        Icon(Icons.TuneW500Rounded, null, Modifier.size(AssistChipDefaults.IconSize))
                                    },
                                )
                            }
                        }
                    }
                },
                trailingContent = {
                    Switch(checked = accountPrefs.enabled, onCheckedChange = null)
                },
                shapes = ListItemDefaults.expressiveSegmentedShapes(index, accounts.size),
                colors = ListItemDefaults.expressiveSegmentedColors(),
            ) { Text(account.address) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SystemSection(platformActions: PlatformNotificationActions) {
    var ignoringBattery by remember { mutableStateOf(platformActions.isIgnoringBatteryOptimizations()) }

    Spacer(Modifier.height(4.dp))
    SettingsSectionHeader(Res.string.system_section)
    SegmentedListLayout {
        ListItem(
            onClick = {
                platformActions.requestIgnoreBatteryOptimizations()
                ignoringBattery = platformActions.isIgnoringBatteryOptimizations()
            },
            leadingContent = {
                Surface(
                    shape = MaterialShapes.Cookie9Sided.toShape(),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Icon(
                        Icons.BatterySaverW500Rounded,
                        null,
                        Modifier.padding(12.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            },
            supportingContent = {
                Text(
                    stringResource(
                        if (ignoringBattery) Res.string.battery_optimization_allowed
                        else Res.string.battery_optimization_restricted,
                    ),
                )
            },
            trailingContent = {
                Icon(
                    if (ignoringBattery) Icons.CheckW500Rounded else Icons.ChevronRightW500Rounded,
                    null,
                )
            },
            shapes = ListItemDefaults.expressiveSegmentedShapes(0, 1),
            colors = ListItemDefaults.expressiveSegmentedColors(),
        ) { Text(stringResource(Res.string.battery_optimization)) }
    }
}

@Composable
private fun PushStatusBanner(state: PushConnectionState) {
    val (container, content, textRes) = when (state) {
        PushConnectionState.Connected -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            Res.string.push_status_connected,
        )
        PushConnectionState.Connecting -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            Res.string.push_status_connecting,
        )
        PushConnectionState.Fallback, PushConnectionState.Disabled -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            Res.string.push_status_fallback,
        )
    }
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                if (state == PushConnectionState.Connected) Icons.BoltW500Rounded else Icons.SyncW500Rounded,
                contentDescription = null,
            )
            Text(stringResource(textRes), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private val SyncInterval.labelRes: StringResource
    get() = when (this) {
        SyncInterval.Instant -> Res.string.sync_interval_instant
        SyncInterval.Minutes15 -> Res.string.sync_interval_15m
        SyncInterval.Minutes30 -> Res.string.sync_interval_30m
        SyncInterval.Minutes60 -> Res.string.sync_interval_60m
        SyncInterval.Manual -> Res.string.sync_interval_manual
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalSharedTransitionApi::class)
@Composable
private fun QuickActionOrder(actions: List<NotificationQuickAction>, onReorder: (List<NotificationQuickAction>) -> Unit) {
    fun move(from: Int, to: Int) = onReorder(actions.toMutableList().apply { add(to, removeAt(from)) })

    val motion = MaterialTheme.motionScheme.defaultSpatialSpec<Rect>()

    LookaheadScope {
        SegmentedListLayout {
            actions.forEachIndexed { index, action ->
                // The key moves the row with its action, so its bounds can animate.
                key(action) {
                    val label = stringResource(action.labelRes)
                    ListItem(
                        headlineContent = { Text(label) },
                        trailingContent = {
                            Row {
                                IconButton(onClick = { move(index, index - 1) }, enabled = index > 0) {
                                    Icon(Icons.ExpandMoreW500Rounded, stringResource(Res.string.move_action_up, label), Modifier.rotate(180f))
                                }
                                IconButton(onClick = { move(index, index + 1) }, enabled = index < actions.lastIndex) {
                                    Icon(Icons.ExpandMoreW500Rounded, stringResource(Res.string.move_action_down, label))
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier
                            .animateBounds(this@LookaheadScope, boundsTransform = { _, _ -> motion })
                            .clip(ListItemDefaults.expressiveSegmentedShapes(index, actions.size).shape),
                    )
                }
            }
        }
    }
}

private val NotificationQuickAction.labelRes: StringResource
    get() = when (this) {
        NotificationQuickAction.MarkRead -> Res.string.mark_read_action
        NotificationQuickAction.Archive -> Res.string.archive_action
        NotificationQuickAction.Delete -> Res.string.delete_action
        NotificationQuickAction.Star -> Res.string.add_star
        NotificationQuickAction.Reply -> Res.string.reply
    }
