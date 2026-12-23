package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.WithAccountAvatars
import it.maicol07.mmail.ui.components.AttachmentChip
import it.maicol07.mmail.ui.components.mailSharedBounds
import it.maicol07.mmail.ui.components.receivedLabel
import org.jetbrains.compose.resources.stringResource

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
fun SharedTransitionScope.MessageList(
    conversations: List<Conversation>, folder: Folder, filter: MailFilter, query: String,
    /** The [Conversation.key] of the open message. */
    selectedKey: String?,
    /** The rows checked for a bulk action, by [Conversation.key]; while there are any, tapping a row checks it instead of opening it. */
    checkedKeys: Set<String>, onCheck: (Conversation) -> Unit,
    /** Account names by ID, shown on each row while messages of several accounts are listed. */
    accountNames: Map<String, String>,
    onOpen: (AccountMail) -> Unit, onStar: (AccountMail) -> Unit, onAttachment: (AccountMail) -> Unit,
    onFilter: (MailFilter) -> Unit,
    swipeLeft: SwipeAction, swipeRight: SwipeAction, canSwipe: (SwipeAction, Conversation) -> Boolean, onSwipe: (SwipeAction, Conversation) -> Unit,
    hasMore: Boolean, loading: Boolean, loadFailed: Boolean,
    onLoadMore: () -> Unit, onRefresh: () -> Unit,
    scrollState: LazyListState, visibilityScope: AnimatedVisibilityScope?,
    modifier: Modifier = Modifier,
) {
    val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val reachedEnd by remember(scrollState) {
        derivedStateOf {
            val layout = scrollState.layoutInfo
            layout.totalItemsCount > 0 &&
                layout.visibleItemsInfo.lastOrNull()?.index == layout.totalItemsCount - 1
        }
    }
    LaunchedEffect(reachedEnd, hasMore, loading, loadFailed, conversations.size) {
        if (reachedEnd && hasMore && !loading && !loadFailed) onLoadMore()
    }
    val refreshLabel = stringResource(Res.string.refresh_mail)
    val loadMoreLabel = stringResource(Res.string.load_more)
    val title = folderTitle(folder)
    PullToRefreshBox(isRefreshing = loading, onRefresh = onRefresh, modifier = modifier.semantics { paneTitle = title }) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("message-list").semantics {
                customActions = buildList {
                    add(CustomAccessibilityAction(refreshLabel) { onRefresh(); true })
                    if (hasMore) add(CustomAccessibilityAction(loadMoreLabel) { onLoadMore(); true })
                }
            },
            state = scrollState,
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp,
                bottom = 96.dp + WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            title,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                        )
                        val unread = conversations.sumOf { row -> row.messages.count { it.unread } }
                        if (conversations.isNotEmpty()) {
                            Text(
                                if (unread > 0) stringResource(Res.string.unread_count, unread)
                                else stringResource(Res.string.message_count, conversations.sumOf { it.messages.size }),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    FilterMenu(filter, onFilter)
                }
            }
            if (conversations.isEmpty()) {
                item {
                    MailEmptyState(
                        Icons.SearchW500Rounded,
                        stringResource(if (query.isBlank() && filter == MailFilter.All) Res.string.no_messages else Res.string.no_results),
                        stringResource(if (query.isBlank() && filter == MailFilter.All) Res.string.empty_folder else Res.string.try_search),
                        Modifier.fillParentMaxWidth().fillParentMaxHeight(0.7f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            conversations.groupBy { it.shown.mail.receivedAt?.let(::dateSection) }.forEach { (section, rows) ->
                if (section != null) item(key = "section:${section.key}") {
                    Text(
                        stringResource(section), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() }.padding(start = 8.dp, top = 12.dp, bottom = 6.dp).animateItem(fadeSpec, placementSpec, fadeSpec),
                    )
                }
                itemsIndexed(rows, key = { _, item -> item.key }) { index, item ->
                    MessageRow(
                        item, accountNames[item.shown.accountId], index, rows.lastIndex, selectedKey == item.key,
                        if (checkedKeys.isEmpty()) null else item.key in checkedKeys, onCheck,
                        onOpen, onStar, onAttachment,
                        swipeLeft.takeIf { canSwipe(it, item) }, swipeRight.takeIf { canSwipe(it, item) }, onSwipe,
                        visibilityScope, Modifier.animateItem(fadeInSpec = fadeSpec, placementSpec = placementSpec, fadeOutSpec = fadeSpec),
                    )
                }
            }
        }
    }
}

/** Groups by the device's local calendar day; messages without a server timestamp are not sectioned. */
private fun dateSection(epochMillis: Long): StringResource {
    val today = LocalDate.now()
    val date = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()
    return when {
        !date.isBefore(today) -> Res.string.section_today
        date == today.minusDays(1) -> Res.string.section_yesterday
        else -> Res.string.section_earlier
    }
}

val MailFilter.title: StringResource
    get() = when (this) {
        MailFilter.All -> Res.string.all
        MailFilter.Unread -> Res.string.unread
        MailFilter.Attachments -> Res.string.attachments
    }

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun FilterMenu(filter: MailFilter, onFilter: (MailFilter) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val title = stringResource(filter.title)
    val description = stringResource(Res.string.filters_active, title)
    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag("message-filter").semantics { contentDescription = description },
        ) {
            Text(title, maxLines = 1)
            Icon(Icons.ExpandMoreW500Rounded, null, Modifier.padding(start = 4.dp).size(18.dp))
        }
        DropdownMenuPopup(expanded, onDismissRequest = { expanded = false }) {
            val groups = MailFilter.entries.partition { it == MailFilter.All }.toList()
            groups.forEachIndexed { groupIndex, items ->
                if (groupIndex > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(groupIndex, groups.size)) {
                    items.forEachIndexed { index, item ->
                        SelectableDropdownMenuItem(
                            selected = item == filter,
                            onClick = { expanded = false; onFilter(item) },
                            text = { Text(stringResource(item.title)) },
                            shapes = MenuDefaults.itemShape(index, items.size),
                            selectedLeadingIcon = { Icon(Icons.CheckW500Rounded, null) },
                        )
                    }
                }
            }
        }
    }
}

private fun SwipeAction.label(mail: Mail): StringResource = when (this) {
    SwipeAction.None -> Res.string.swipe_none
    SwipeAction.Archive -> Res.string.archive_action
    SwipeAction.Delete -> Res.string.delete_action
    SwipeAction.ToggleRead -> if (mail.unread) Res.string.mark_read_action else Res.string.mark_unread_action
    SwipeAction.ToggleStar -> if (mail.starred) Res.string.remove_star else Res.string.add_star
}

private fun SwipeAction.icon(mail: Mail): ImageVector = when (this) {
    SwipeAction.None -> Icons.CloseW500Rounded
    SwipeAction.Archive -> Icons.ArchiveW500Rounded
    SwipeAction.Delete -> Icons.DeleteW500Rounded
    SwipeAction.ToggleRead -> if (mail.unread) Icons.MarkEmailReadW500Rounded else Icons.MarkEmailUnreadW500Rounded
    SwipeAction.ToggleStar -> if (mail.starred) Icons.StarW500Rounded else Icons.StarW500RoundedFill
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
private fun SharedTransitionScope.MessageRow(
    conversation: Conversation, accountName: String?, index: Int, lastIndex: Int, selected: Boolean,
    /** Null outside selection mode. */
    checked: Boolean?, onCheck: (Conversation) -> Unit,
    onOpen: (AccountMail) -> Unit, onStar: (AccountMail) -> Unit, onAttachment: (AccountMail) -> Unit,
    swipeLeft: SwipeAction?, swipeRight: SwipeAction?, onSwipe: (SwipeAction, Conversation) -> Unit,
    visibilityScope: AnimatedVisibilityScope?, modifier: Modifier,
) {
    val item = conversation.shown
    // The row stays marked as unread while any of its messages is.
    val mail = item.mail.copy(unread = conversation.unread)
    val shape = RoundedCornerShape(
        topStart = if (index == 0) 24.dp else 6.dp,
        topEnd = if (index == 0) 24.dp else 6.dp,
        bottomStart = if (index == lastIndex) 24.dp else 6.dp,
        bottomEnd = if (index == lastIndex) 24.dp else 6.dp,
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            checked ?: selected -> MaterialTheme.colorScheme.secondaryContainer
            mail.unread -> MaterialTheme.colorScheme.surfaceContainerLowest
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val startToEnd = if (leftToRight) swipeRight else swipeLeft
    val endToStart = if (leftToRight) swipeLeft else swipeRight
    val dismissState = rememberSwipeToDismissBoxState()
    val direction by remember(dismissState) { derivedStateOf { dismissState.dismissDirection } }
    val scope = rememberCoroutineScope()
    val swiped by rememberUpdatedState { value: SwipeToDismissBoxValue ->
        (if (value == SwipeToDismissBoxValue.StartToEnd) startToEnd else endToStart)?.let { onSwipe(it, conversation) }
    }
    // SwipeToDismissBox calls a changed callback again until the row is back, which would repeat toggles; keep one instance.
    // The row returns to place; the provider removes it from the folder only after the move succeeds.
    val onDismiss = remember(dismissState) {
        { value: SwipeToDismissBoxValue ->
            swiped(value)
            scope.launch { dismissState.reset() }
            Unit
        }
    }
    val swipeActions = listOfNotNull(swipeLeft, swipeRight).distinct().map { it to stringResource(it.label(mail)) }
    val checkable = !mail.readOnly
    val unreadLabel = if (mail.unread) stringResource(Res.string.unread) else null
    val checkLabel = stringResource(if (checked == true) Res.string.deselect_message else Res.string.select_message_action)
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = startToEnd != null,
        enableDismissFromEndToStart = endToStart != null,
        gesturesEnabled = startToEnd != null || endToStart != null,
        onDismiss = onDismiss,
        modifier = modifier,
        backgroundContent = {
            val action = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> startToEnd
                SwipeToDismissBoxValue.EndToStart -> endToStart
                SwipeToDismissBoxValue.Settled -> null
            }
            if (action != null) {
                Surface(
                    Modifier.fillMaxSize(), shape = shape,
                    color = if (action == SwipeAction.Delete) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
                ) {
                    Row(
                        Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.Start else Alignment.End),
                    ) {
                        Icon(action.icon(mail), null)
                        Text(stringResource(action.label(mail)), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        },
    ) {
        Surface(
            shape = shape,
            color = containerColor,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                // On the clickable node, so the selection is read with the message.
                Modifier.semantics {
                    // Keeps the star after the message, whatever their positions.
                    isTraversalGroup = true
                    // Outside selection mode, "not selected" would be read on every message.
                    if (checked != null || selected) this.selected = checked ?: true
                    customActions = swipeActions.map { (action, label) -> CustomAccessibilityAction(label) { onSwipe(action, conversation); true } } +
                        listOfNotNull(CustomAccessibilityAction(checkLabel) { onCheck(conversation); true }.takeIf { checkable })
                }.combinedClickable(
                    onClickLabel = checkLabel.takeIf { checked != null && checkable },
                    onLongClickLabel = checkLabel.takeIf { checkable },
                    onLongClick = if (checkable) ({ onCheck(conversation) }) else null,
                    onClick = { if (checked == null) onOpen(item) else if (checkable) onCheck(conversation) },
                ).padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (checked == true) Surface(Modifier.size(44.dp), CircleShape, MaterialTheme.colorScheme.primary) {
                    Icon(Icons.CheckW500Rounded, unreadLabel, Modifier.padding(10.dp))
                } else WithAccountAvatars(item.accountId) { SenderAvatar(
                    mail.sender, mail.id.hashCode(), mailSharedBounds(conversation.key to "avatar", visibilityScope).semantics { unreadLabel?.let { contentDescription = it } }, address = mail.address,
                    shape = if (mail.unread) RoundedCornerShape(16.dp) else CircleShape,
                ) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            mail.sender, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (mail.unread) FontWeight.Bold else FontWeight.Medium,
                        )
                        if (conversation.messages.size > 1) {
                            val count = stringResource(Res.string.message_count, conversation.messages.size)
                            Badge(
                                Modifier.clearAndSetSemantics { contentDescription = count },
                                containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) { Text("${conversation.messages.size}") }
                        }
                        Text(
                            receivedLabel(mail.receivedAt), style = MaterialTheme.typography.labelSmall,
                            color = if (mail.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (mail.unread) FontWeight.Bold else null,
                        )
                    }
                    Text(
                        mail.subject, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = mailSharedBounds(conversation.key to "subject", visibilityScope),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (mail.unread) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        mail.body.replace("\n", " "), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (accountName != null) Text(
                        accountName, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                    if (mail.hasAttachments) {
                        val first = mail.attachments.firstOrNull()
                        AttachmentChip(
                            first?.name ?: stringResource(Res.string.open_attachments), { onAttachment(item) },
                            mailSharedBounds(conversation.key to "attachment", visibilityScope),
                            icon = if (first != null) Icons.DescriptionW500Rounded else Icons.AttachFileW500Rounded,
                        )
                    }
                }
                if (!mail.readOnly) MailAction(
                    if (mail.starred) Icons.StarW500RoundedFill else Icons.StarW500Rounded,
                    stringResource(if (mail.starred) Res.string.remove_star else Res.string.add_star),
                    onClick = { onStar(item) },
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun MailEmptyState(icon: ImageVector, title: String, description: String, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(icon, null, modifier = Modifier.padding(28.dp).size(48.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
