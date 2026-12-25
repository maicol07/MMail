package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.AddW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.InboxW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.SettingsW500Rounded
import it.maicol07.mmail.data.ALL_ACCOUNTS
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.data.ProviderKind
import it.maicol07.mmail.data.PushConnectionRegistry
import it.maicol07.mmail.data.PushConnectionState
import it.maicol07.mmail.data.combined
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.WithAccountAvatars
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedColors
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The views shown last. It outlives the screen of each view, so the next one can animate in from the previous. */
class ShownViews {
    var list: String? = null
    var avatar: String? = null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccountSwitcherButton(
    account: String,
    accounts: List<MailAccount>,
    /** The shown account ID, or [ALL_ACCOUNTS]. */
    viewId: String?,
    shownViews: ShownViews,
    busy: Boolean,
    onClick: () -> Unit,
    onQuickSwitch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pushStates by PushConnectionRegistry.states.collectAsState()
    val pushState = pushStates.combined()
    val showFallbackDot = pushState == PushConnectionState.Fallback
    val fallbackLabel = stringResource(Res.string.push_status_fallback_short)
    val label = if (showFallbackDot) "${stringResource(Res.string.account_switcher, account)} · $fallbackLabel"
    else stringResource(Res.string.account_switcher, account)
    val views = accounts.map { it.id } + ALL_ACCOUNTS
    // The avatars sit on a vertical strip: dragging down reveals the next view, dragging up the previous one.
    val travel = with(LocalDensity.current) { 48.dp.toPx() }
    val switchDistance = travel / 2
    val flingVelocity = with(LocalDensity.current) { 125.dp.toPx() }
    // The previous view, while its avatar slides out after a switch that was not swiped here.
    var leavingId by remember { mutableStateOf(shownViews.avatar?.takeIf { it != viewId && it in views }) }
    val enterDirection = if (views.indexOf(viewId) > views.indexOf(leavingId)) 1 else -1
    val offset = remember(travel) {
        Animatable(if (leavingId == null) 0f else -enterDirection * travel).apply { updateBounds(-travel, travel) }
    }
    val dragged by remember(offset) { derivedStateOf { offset.value != 0f } }
    val settleSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    LaunchedEffect(offset) {
        shownViews.avatar = viewId
        if (leavingId != null) offset.animateTo(0f, settleSpec)
        leavingId = null
    }
    val scope = rememberCoroutineScope()
    val currentBusy by rememberUpdatedState(busy)
    // The view just swiped to, shown until the queued switch completes or fails.
    var pendingId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(viewId, busy, pendingId) {
        if (pendingId != null && (!busy || pendingId == viewId)) {
            pendingId = null
            shownViews.avatar = viewId
        }
    }
    val shownId = pendingId ?: viewId
    val neighbor: (Int) -> String = { delta -> views[(views.indexOf(shownId).coerceAtLeast(0) + delta).mod(views.size)] }
    val swipeModifier = Modifier.draggable(
        state = rememberDraggableState { delta ->
            leavingId = null
            // Applied at once: a queued snap would cancel the settling animation after the release.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { offset.snapTo(offset.value + delta) }
        },
        orientation = Orientation.Vertical,
        enabled = views.size >= 3,
        onDragStopped = { velocity ->
            val direction = if (offset.value > 0f) 1 else -1
            val speed = velocity * direction
            // A busy mailbox cannot switch: the avatar springs back.
            val switches = !currentBusy && offset.value != 0f &&
                (speed > flingVelocity || (abs(offset.value) > switchDistance && speed > -flingVelocity))
            offset.animateTo(if (switches) direction * travel else 0f, settleSpec, velocity)
            if (switches) {
                val target = neighbor(direction)
                // Set first: the switch can replace this button before it recomposes.
                shownViews.avatar = target
                onQuickSwitch(target)
                pendingId = target
                offset.snapTo(0f)
            }
        },
    )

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
                val leaving = leavingId
                for (slot in if (leaving != null) listOf(-enterDirection, 0) else if (dragged) listOf(-1, 0, 1) else listOf(0)) {
                    val id = if (slot == 0) shownId else leaving ?: neighbor(slot)
                    key(id) {
                        Box(Modifier.graphicsLayer { translationY = offset.value - slot * travel }) {
                            val address = if (id == viewId) account else accounts.find { it.id == id }?.address.orEmpty()
                            if (id == ALL_ACCOUNTS) AllAccountsAvatar(34.dp) else WithAccountAvatars(id) {
                                SenderAvatar(name = address, index = 0, address = address, owner = true, shape = CircleShape, size = 34.dp)
                            }
                        }
                    }
                }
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
    accounts: List<MailAccount>,
    /** The shown account ID, or [ALL_ACCOUNTS]. */
    viewId: String?,
    busy: Boolean,
    onSelectAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    // Switching replaces the whole screen, sheet included, so it waits for the sheet to close.
    val close: (() -> Unit) -> Unit = { then -> scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss(); then() } }
    // Null is the entry for every account together.
    val entries = (if (accounts.size > 1) listOf<MailAccount?>(null) else emptyList()) + accounts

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
            SegmentedListLayout {
                entries.forEachIndexed { index, item ->
                    val id = item?.id ?: ALL_ACCOUNTS
                    val active = id == viewId
                    val title = item?.address ?: stringResource(Res.string.all_accounts)
                    val switchLabel = stringResource(Res.string.switch_to_account, title)
                    ListItem(
                        selected = active,
                        onClick = { close { if (!active) onSelectAccount(id) } },
                        enabled = active || !busy,
                        modifier = if (active) Modifier else Modifier.semantics { contentDescription = switchLabel },
                        shapes = ListItemDefaults.expressiveSegmentedShapes(index, entries.size),
                        colors = ListItemDefaults.expressiveSegmentedColors(),
                        leadingContent = {
                            if (item == null) AllAccountsAvatar(40.dp) else WithAccountAvatars(item.id) {
                                SenderAvatar(item.address, 2, address = item.address, owner = true, size = 40.dp)
                            }
                        },
                        trailingContent = { RadioButton(active, onClick = null, enabled = active || !busy) },
                        supportingContent = item?.let { { Text(providerDisplayName(it.provider)) } },
                    ) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
private fun AllAccountsAvatar(size: Dp) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.size(size)) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.InboxW500Rounded, null, Modifier.size(size * 0.6f)) }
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
