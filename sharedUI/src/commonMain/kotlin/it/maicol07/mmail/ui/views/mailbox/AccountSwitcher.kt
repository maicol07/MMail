package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.AddW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.SettingsW500Rounded
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.ProviderKind
import it.maicol07.mmail.data.PushConnectionRegistry
import it.maicol07.mmail.data.PushConnectionState
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccountSwitcherButton(
    account: String,
    accounts: List<MailAccount>,
    accountId: String?,
    busy: Boolean,
    onClick: () -> Unit,
    onQuickSwitch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pushState by PushConnectionRegistry.state.collectAsState()
    val showFallbackDot = pushState == PushConnectionState.Fallback
    val fallbackLabel = stringResource(Res.string.push_status_fallback_short)
    val label = if (showFallbackDot) "${stringResource(Res.string.account_switcher, account)} · $fallbackLabel"
    else stringResource(Res.string.account_switcher, account)
    val swipeThresholdPx = with(LocalDensity.current) { 24.dp.toPx() }
    val currentAccounts by rememberUpdatedState(accounts)
    val currentAccountId by rememberUpdatedState(accountId)
    val currentBusy by rememberUpdatedState(busy)
    val currentOnQuickSwitch by rememberUpdatedState(onQuickSwitch)

    val swipeModifier = Modifier.pointerInput(Unit) {
        var totalDrag = 0f
        var switched = false
        detectVerticalDragGestures(
            onDragStart = {
                totalDrag = 0f
                switched = false
            },
            onVerticalDrag = { _, dragAmount ->
                if (switched || currentBusy || currentAccounts.size < 2) return@detectVerticalDragGestures
                totalDrag += dragAmount
                if (totalDrag > swipeThresholdPx || totalDrag < -swipeThresholdPx) {
                    val index = currentAccounts.indexOfFirst { it.id == currentAccountId }.coerceAtLeast(0)
                    val delta = if (totalDrag > 0f) 1 else -1
                    val nextIndex = (index + delta + currentAccounts.size) % currentAccounts.size
                    currentOnQuickSwitch(currentAccounts[nextIndex].id)
                    switched = true
                }
            },
        )
    }

    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier
                .size(48.dp)
                .testTag("toolbar-account-switcher")
                .then(swipeModifier)
                .semantics { contentDescription = label },
        ) {
            Box(contentAlignment = Alignment.Center) {
                SenderAvatar(
                    name = account,
                    index = 0,
                    address = account,
                    owner = true,
                    shape = CircleShape,
                    size = 34.dp,
                )
                if (showFallbackDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(11.dp)
                            .background(MaterialTheme.colorScheme.error, CircleShape)
                            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccountSwitcherSheet(
    account: String,
    accounts: List<MailAccount>,
    accountId: String?,
    busy: Boolean,
    onSelectAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val active = accounts.find { it.id == accountId }
    val others = accounts.filter { it.id != accountId }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    SenderAvatar(
                        name = account,
                        index = 0,
                        address = account,
                        owner = true,
                        shape = CircleShape,
                        size = 48.dp,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            account,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        active?.let {
                            Text(
                                providerDisplayName(it.provider),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            if (others.isNotEmpty()) {
                SegmentedListLayout {
                    others.forEachIndexed { index, item ->
                        val switchLabel = stringResource(Res.string.switch_to_account, item.address)
                        ListItem(
                            onClick = { onSelectAccount(item.id) },
                            enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = switchLabel },
                            shapes = ListItemDefaults.expressiveSegmentedShapes(index, others.size),
                            colors = ListItemDefaults.segmentedColors(),
                            leadingContent = {
                                // Initials only: the owner photo endpoint belongs to the active account, not to this one.
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            item.address.take(1).uppercase(),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            },
                            supportingContent = { Text(providerDisplayName(item.provider)) },
                        ) {
                            Text(item.address, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            SegmentedListLayout {
                ListItem(
                    onClick = onAddAccount,
                    enabled = !busy,
                    shapes = ListItemDefaults.expressiveSegmentedShapes(0, 2),
                    colors = ListItemDefaults.segmentedColors(),
                    leadingContent = { Icon(Icons.AddW500Rounded, null) },
                ) { Text(stringResource(Res.string.add_account)) }
                ListItem(
                    onClick = onSettings,
                    shapes = ListItemDefaults.expressiveSegmentedShapes(1, 2),
                    colors = ListItemDefaults.segmentedColors(),
                    leadingContent = { Icon(Icons.SettingsW500Rounded, null) },
                ) { Text(stringResource(Res.string.settings)) }
            }
        }
    }
}

@Composable
private fun providerDisplayName(kind: ProviderKind): String = stringResource(
    when (kind) {
        ProviderKind.Outlook -> Res.string.provider_outlook
        ProviderKind.Google -> Res.string.provider_google
        ProviderKind.ExchangeActiveSync -> Res.string.provider_eas
        ProviderKind.Imap -> Res.string.provider_imap
    },
)
