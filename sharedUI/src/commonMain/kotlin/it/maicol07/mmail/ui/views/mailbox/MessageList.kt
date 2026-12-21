package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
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
import it.maicol07.mmail.ui.components.AttachmentChip
import it.maicol07.mmail.ui.components.mailSharedBounds
import it.maicol07.mmail.ui.components.receivedLabel
import org.jetbrains.compose.resources.stringResource

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
fun SharedTransitionScope.MessageList(
    messages: List<Mail>, folder: Folder, filter: MailFilter, query: String, selectedId: String?,
    onOpen: (Mail) -> Unit, onStar: (String) -> Unit, onAttachment: (Mail) -> Unit,
    onFilter: (MailFilter) -> Unit,
    swipeLeft: SwipeAction, swipeRight: SwipeAction, canSwipe: (SwipeAction, Mail) -> Boolean, onSwipe: (SwipeAction, Mail) -> Unit,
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
    LaunchedEffect(reachedEnd, hasMore, loading, loadFailed, messages.size) {
        if (reachedEnd && hasMore && !loading && !loadFailed) onLoadMore()
    }
    val refreshLabel = stringResource(Res.string.refresh_mail)
    val loadMoreLabel = stringResource(Res.string.load_more)
    PullToRefreshBox(isRefreshing = loading, onRefresh = onRefresh, modifier = modifier) {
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
                Column(
                    Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            folderTitle(folder),
                            style = MaterialTheme.typography.headlineSmallEmphasized,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val unread = messages.count { it.unread }
                        if (unread > 0) {
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                                Text(
                                    stringResource(Res.string.unread_count, unread),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        } else if (messages.isNotEmpty()) {
                            Text(
                                stringResource(Res.string.message_count, messages.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    FilterChipRow(filter, onFilter)
                }
            }
            if (messages.isEmpty()) {
                item {
                    MailEmptyState(
                        Icons.SearchW500Rounded,
                        stringResource(if (query.isBlank() && filter == MailFilter.All) Res.string.no_messages else Res.string.no_results),
                        stringResource(if (query.isBlank() && filter == MailFilter.All) Res.string.empty_folder else Res.string.try_search),
                        Modifier.fillParentMaxWidth().fillParentMaxHeight(0.7f),
                    )
                }
            }
            messages.groupBy { mail -> mail.receivedAt?.let(::dateSection) }.forEach { (section, sectionMessages) ->
                if (section != null) item(key = "section:${section.key}") {
                    Text(
                        stringResource(section), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 6.dp).animateItem(fadeSpec, placementSpec, fadeSpec),
                    )
                }
                itemsIndexed(sectionMessages, key = { _, mail -> mail.id }) { index, mail ->
                    MessageRow(
                        mail, index, sectionMessages.lastIndex, selectedId == mail.id,
                        onOpen, onStar, onAttachment,
                        swipeLeft.takeIf { canSwipe(it, mail) }, swipeRight.takeIf { canSwipe(it, mail) }, onSwipe,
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
private fun FilterChipRow(filter: MailFilter, onFilter: (MailFilter) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MailFilter.entries.forEach { item ->
            val selected = filter == item
            FilterChip(
                selected = selected,
                onClick = { onFilter(item) },
                label = { Text(stringResource(item.title)) },
                leadingIcon = if (selected) ({
                    Icon(Icons.CheckW500Rounded, null, Modifier.size(FilterChipDefaults.IconSize))
                }) else null,
                shape = CircleShape,
                modifier = Modifier.semantics { role = Role.RadioButton },
            )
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
    mail: Mail, index: Int, lastIndex: Int, selected: Boolean,
    onOpen: (Mail) -> Unit, onStar: (String) -> Unit, onAttachment: (Mail) -> Unit,
    swipeLeft: SwipeAction?, swipeRight: SwipeAction?, onSwipe: (SwipeAction, Mail) -> Unit,
    visibilityScope: AnimatedVisibilityScope?, modifier: Modifier,
) {
    val shape = RoundedCornerShape(
        topStart = if (index == 0) 24.dp else 6.dp,
        topEnd = if (index == 0) 24.dp else 6.dp,
        bottomStart = if (index == lastIndex) 24.dp else 6.dp,
        bottomEnd = if (index == lastIndex) 24.dp else 6.dp,
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            selected -> MaterialTheme.colorScheme.secondaryContainer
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
        (if (value == SwipeToDismissBoxValue.StartToEnd) startToEnd else endToStart)?.let { onSwipe(it, mail) }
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
            modifier = Modifier.fillMaxWidth().semantics {
                this.selected = selected
                customActions = swipeActions.map { (action, label) -> CustomAccessibilityAction(label) { onSwipe(action, mail); true } }
            },
        ) {
            Row(
                Modifier.clickable(onClick = { onOpen(mail) }).padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SenderAvatar(
                    mail.sender, mail.id.hashCode(), mailSharedBounds(mail.id to "avatar", visibilityScope), address = mail.address,
                    shape = if (mail.unread) RoundedCornerShape(16.dp) else CircleShape,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            mail.sender, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (mail.unread) FontWeight.Bold else FontWeight.Medium,
                        )
                        Text(
                            receivedLabel(mail.receivedAt), style = MaterialTheme.typography.labelSmall,
                            color = if (mail.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (mail.unread) FontWeight.Bold else null,
                        )
                    }
                    Text(
                        mail.subject, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = mailSharedBounds(mail.id to "subject", visibilityScope),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (mail.unread) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        mail.body.replace("\n", " "), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (mail.hasAttachments) {
                        val first = mail.attachments.firstOrNull()
                        AttachmentChip(
                            first?.name ?: stringResource(Res.string.open_attachments), { onAttachment(mail) },
                            mailSharedBounds(mail.id to "attachment", visibilityScope),
                            icon = if (first != null) Icons.DescriptionW500Rounded else Icons.AttachFileW500Rounded,
                        )
                    }
                }
                if (!mail.readOnly) MailAction(
                    if (mail.starred) Icons.StarW500RoundedFill else Icons.StarW500Rounded,
                    stringResource(if (mail.starred) Res.string.remove_star else Res.string.add_star),
                    onClick = { onStar(mail.id) },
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
