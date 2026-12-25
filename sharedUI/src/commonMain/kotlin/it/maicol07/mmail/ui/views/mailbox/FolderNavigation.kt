package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

val LocalAccountFolders = staticCompositionLocalOf<List<AccountFolder>> { emptyList() }

@Composable
fun folderTitle(folder: Folder): String {
    val title = when (folder) {
        Folder.Inbox -> Res.string.inbox
        Folder.Starred -> Res.string.starred
        Folder.Sent -> Res.string.sent
        Folder.Drafts -> Res.string.drafts
        Folder.Archive -> Res.string.archive
        Folder.Trash -> Res.string.trash
        Folder.Junk -> Res.string.junk
        else -> null
    }
    return title?.let { stringResource(it) } ?: folderPath(folder, LocalAccountFolders.current)
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun FolderNavigationRail(
    mailbox: MailboxState,
    selected: Folder,
    onSelect: (Folder) -> Unit,
    onSettings: () -> Unit,
    railState: WideNavigationRailState,
    permanent: Boolean,
    hideOnCollapse: Boolean,
    account: String = "",
    accountId: String? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val railExpanded = railState.targetValue == WideNavigationRailValue.Expanded
    val railColors = WideNavigationRailDefaults.colors(
        containerColor = colors.surfaceContainerLow,
        modalContainerColor = colors.surfaceContainerLow,
    )
    val content: @Composable () -> Unit = {
        FolderNavigationContent(
            mailbox = mailbox,
            selected = selected,
            onSelect = onSelect,
            onSettings = onSettings,
            railExpanded = railExpanded,
            onExpandRail = { scope.launch { railState.expand() } },
            // A hidden rail closes with the scrim or back; the others need a button to become an icon rail.
            onCollapseRail = { scope.launch { railState.collapse() }; Unit }.takeUnless { hideOnCollapse && !permanent },
            account = account,
            accountId = accountId,
        )
    }
    val contentPadding = PaddingValues(top = 8.dp)
    if (permanent) {
        WideNavigationRail(
            modifier = modifier,
            state = railState,
            colors = railColors,
            contentPadding = contentPadding,
            content = content,
        )
    } else {
        ModalWideNavigationRail(
            modifier = modifier,
            state = railState,
            hideOnCollapse = hideOnCollapse,
            expandedShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
            colors = railColors,
            contentPadding = contentPadding,
            content = content,
        )
    }
}

/** The rail measures its content 20 dp narrower than itself; expanded rows take that space back. */
private fun Modifier.fillRailWidth(): Modifier = layout { measurable, constraints ->
    val reserved = 20.dp.roundToPx()
    val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + reserved))
    layout(placeable.width - reserved, placeable.height) { placeable.place(0, 0) }
}

@Composable
private fun FolderNavigationContent(
    mailbox: MailboxState,
    selected: Folder,
    onSelect: (Folder) -> Unit,
    onSettings: () -> Unit,
    railExpanded: Boolean,
    onExpandRail: () -> Unit,
    onCollapseRail: (() -> Unit)?,
    account: String,
    accountId: String?,
) {
    val otherFolders = mailbox.folders.map { it.folder }.filterNot { it in Folder.entries }
    val standardFolders = Folder.entries.filterNot { it in mailbox.unavailableFolders }
    var otherFoldersExpanded by rememberSaveable(accountId) { mutableStateOf(selected !in Folder.entries) }

    Column(if (railExpanded) Modifier.fillRailWidth() else Modifier) {
        if (railExpanded) {
            ExpandedRailHeader(account, onCollapseRail)
            HorizontalDivider(Modifier.padding(bottom = 8.dp))
        } else {
            IconButton(onClick = onExpandRail, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp).size(48.dp)) {
                Icon(Icons.MenuW500Rounded, contentDescription = stringResource(Res.string.menu))
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            standardFolders.forEach { folder ->
                FolderRailItem(mailbox, folder, selected, onSelect, railExpanded)
            }
            val dividerPadding = if (railExpanded) PaddingValues(vertical = 8.dp) else PaddingValues(horizontal = 20.dp, vertical = 8.dp)
            HorizontalDivider(Modifier.padding(dividerPadding))
            if (otherFolders.isNotEmpty()) {
                val stateLabel = stringResource(if (otherFoldersExpanded) Res.string.expanded else Res.string.collapsed)
                val rotation by animateFloatAsState(
                    if (otherFoldersExpanded) 180f else 0f,
                    MaterialTheme.motionScheme.fastSpatialSpec(),
                )
                RailItem(
                    label = stringResource(Res.string.other_folders),
                    selected = false,
                    onClick = {
                        otherFoldersExpanded = !railExpanded || !otherFoldersExpanded
                        if (!railExpanded) onExpandRail()
                    },
                    railExpanded = railExpanded,
                    modifier = Modifier.semantics { stateDescription = stateLabel },
                    icon = { Icon(Icons.FolderW500Rounded, contentDescription = null) },
                    badge = { Icon(Icons.ExpandMoreW500Rounded, contentDescription = null, modifier = Modifier.rotate(rotation)) },
                )
                AnimatedVisibility(
                    visible = railExpanded && otherFoldersExpanded,
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                ) {
                    Column {
                        otherFolders.forEach { folder ->
                            FolderRailItem(mailbox, folder, selected, onSelect, railExpanded = true)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(dividerPadding))
            }
            RailItem(
                label = stringResource(Res.string.settings),
                selected = false,
                onClick = onSettings,
                railExpanded = railExpanded,
                icon = { Icon(Icons.SettingsW500Rounded, contentDescription = null) },
            )
        }
    }
}

@Composable
private fun ExpandedRailHeader(account: String, onCollapseRail: (() -> Unit)?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (onCollapseRail == null) 28.dp else 16.dp, end = 16.dp),
    ) {
        if (onCollapseRail != null) {
            IconButton(onClick = onCollapseRail, modifier = Modifier.size(48.dp)) {
                Icon(Icons.MenuW500Rounded, contentDescription = stringResource(Res.string.close_folders))
            }
        }
        Column {
            Text(
                stringResource(Res.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                modifier = Modifier.semantics { heading() },
            )
            if (account.isNotBlank()) {
                Text(
                    account,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A full-width drawer row in the expanded rail, an icon above its label in the collapsed one, where [badge] is not shown. */
@Composable
private fun RailItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    railExpanded: Boolean,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    if (railExpanded) {
        NavigationDrawerItem(
            selected = selected,
            onClick = onClick,
            modifier = modifier.padding(horizontal = 12.dp).height(48.dp),
            colors = NavigationDrawerItemDefaults.colors(
                selectedContainerColor = colors.primaryContainer,
                selectedIconColor = colors.onPrimaryContainer,
                selectedTextColor = colors.onPrimaryContainer,
                selectedBadgeColor = colors.onPrimaryContainer,
            ),
            icon = icon,
            badge = badge,
            label = {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
    } else {
        WideNavigationRailItem(
            selected = selected,
            onClick = onClick,
            railExpanded = false,
            modifier = modifier,
            colors = WideNavigationRailItemDefaults.colors(
                selectedIndicatorColor = colors.primaryContainer,
                selectedIconColor = colors.onPrimaryContainer,
                selectedTextColorTopIconPosition = colors.primary,
            ),
            icon = icon,
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
    }
}

@Composable
private fun FolderRailItem(
    mailbox: MailboxState,
    folder: Folder,
    selected: Folder,
    onSelect: (Folder) -> Unit,
    railExpanded: Boolean,
) {
    val unread = mailbox.unreadIn(folder)
    val unreadLabel = stringResource(Res.string.unread_count, unread)
    val isSelected = selected == folder
    val colors = MaterialTheme.colorScheme
    val iconVector = folderIcon(folder, isSelected)
    val unreadSemantics = Modifier.clearAndSetSemantics { contentDescription = unreadLabel }

    RailItem(
        label = folderTitle(folder),
        selected = isSelected,
        onClick = { onSelect(folder) },
        railExpanded = railExpanded,
        icon = {
            if (!railExpanded && unread > 0) {
                BadgedBox(
                    badge = {
                        Badge(
                            unreadSemantics,
                            containerColor = if (isSelected) colors.primary else colors.secondaryContainer,
                            contentColor = if (isSelected) colors.onPrimary else colors.onSecondaryContainer,
                        ) { Text(unread.toString()) }
                    },
                ) { Icon(iconVector, contentDescription = null) }
            } else {
                Icon(iconVector, contentDescription = null)
            }
        },
        badge = if (unread > 0) {
            { Text(unread.toString(), unreadSemantics, style = MaterialTheme.typography.labelMedium) }
        } else null,
    )
}

private fun folderIcon(folder: Folder, selected: Boolean): ImageVector = when (folder) {
    Folder.Inbox -> if (selected) Icons.InboxW500RoundedFill else Icons.InboxW500Rounded
    Folder.Starred -> if (selected) Icons.StarW500RoundedFill else Icons.StarW500Rounded
    Folder.Sent -> if (selected) Icons.SendW500RoundedFill else Icons.SendW500Rounded
    Folder.Drafts -> if (selected) Icons.DraftW500RoundedFill else Icons.DraftW500Rounded
    Folder.Archive -> if (selected) Icons.ArchiveW500RoundedFill else Icons.ArchiveW500Rounded
    Folder.Trash -> if (selected) Icons.DeleteW500RoundedFill else Icons.DeleteW500Rounded
    Folder.Junk -> if (selected) Icons.ReportW500RoundedFill else Icons.ReportW500Rounded
    else -> if (selected) Icons.FolderW500RoundedFill else Icons.FolderW500Rounded
}
