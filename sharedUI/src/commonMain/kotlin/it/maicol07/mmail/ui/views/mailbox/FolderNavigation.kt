package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
    val header: @Composable () -> Unit = {
        if (railExpanded) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = colors.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                ) {
                    Surface(
                        shape = MaterialShapes.Cookie9Sided.toShape(),
                        color = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.MailW500RoundedFill, contentDescription = null, modifier = Modifier.size(20.dp))
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            stringResource(Res.string.app_name),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (account.isNotBlank()) {
                            Text(
                                account,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    FilledTonalIconButton(
                        onClick = { scope.launch { railState.collapse() } },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            if (hideOnCollapse) Icons.CloseW500Rounded else Icons.MenuW500Rounded,
                            contentDescription = stringResource(Res.string.close_folders),
                        )
                    }
                }
            }
        } else {
            Box(Modifier.padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
                FilledTonalIconButton(
                    onClick = { scope.launch { railState.expand() } },
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.MenuW500Rounded, contentDescription = stringResource(Res.string.menu))
                }
            }
        }
    }
    val content: @Composable () -> Unit = {
        FolderNavigationContent(
            mailbox = mailbox,
            selected = selected,
            onSelect = onSelect,
            onSettings = onSettings,
            railExpanded = railExpanded,
            onExpandRail = { scope.launch { railState.expand() } },
            accountId = accountId,
        )
    }
    if (permanent) {
        WideNavigationRail(
            modifier = modifier,
            state = railState,
            colors = railColors,
            header = header,
            content = content,
        )
    } else {
        ModalWideNavigationRail(
            modifier = modifier,
            state = railState,
            hideOnCollapse = hideOnCollapse,
            expandedShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
            colors = railColors,
            header = header,
            content = content,
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun FolderNavigationContent(
    mailbox: MailboxState,
    selected: Folder,
    onSelect: (Folder) -> Unit,
    onSettings: () -> Unit,
    railExpanded: Boolean,
    onExpandRail: () -> Unit,
    accountId: String?,
) {
    val colors = MaterialTheme.colorScheme
    val otherFolders = mailbox.folders.map { it.folder }.filterNot { it in Folder.entries }
    val standardFolders = Folder.entries.filterNot { it in mailbox.unavailableFolders }
    var otherFoldersExpanded by rememberSaveable(accountId) { mutableStateOf(selected !in Folder.entries) }

    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
    ) {
        if (railExpanded) {
            Text(
                stringResource(Res.string.personal_mail),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                modifier = Modifier.semantics { heading() }.padding(start = 24.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
            )
        }
        standardFolders.forEach { folder ->
            FolderRailItem(mailbox, folder, selected, onSelect, railExpanded)
        }
        if (otherFolders.isNotEmpty()) {
            val stateLabel = stringResource(if (otherFoldersExpanded) Res.string.expanded else Res.string.collapsed)
            val rotation by animateFloatAsState(
                if (otherFoldersExpanded) 180f else 0f,
                MaterialTheme.motionScheme.fastSpatialSpec(),
            )
            if (railExpanded) {
                val groupContainerColor by animateColorAsState(
                    if (otherFoldersExpanded) colors.surfaceContainer else colors.surfaceContainerLow,
                    MaterialTheme.motionScheme.defaultEffectsSpec(),
                )
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = groupContainerColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        WideNavigationRailItem(
                            selected = false,
                            onClick = { otherFoldersExpanded = !otherFoldersExpanded },
                            railExpanded = true,
                            colors = folderRailItemColors(),
                            modifier = Modifier.semantics { stateDescription = stateLabel },
                            icon = {
                                Icon(
                                    if (otherFoldersExpanded) Icons.FolderW500RoundedFill else Icons.FolderW500Rounded,
                                    contentDescription = null,
                                )
                            },
                            label = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        stringResource(Res.string.other_folders),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Icon(
                                        Icons.ExpandMoreW500Rounded,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp).rotate(rotation),
                                    )
                                }
                            },
                        )
                        AnimatedVisibility(
                            visible = otherFoldersExpanded,
                            enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                            exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                        ) {
                            Column {
                                otherFolders.forEach { folder ->
                                    FolderRailItem(mailbox, folder, selected, onSelect, railExpanded = true)
                                }
                            }
                        }
                    }
                }
            } else {
                HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                WideNavigationRailItem(
                    selected = false,
                    onClick = {
                        otherFoldersExpanded = true
                        onExpandRail()
                    },
                    railExpanded = false,
                    colors = folderRailItemColors(),
                    modifier = Modifier.semantics { stateDescription = stateLabel },
                    icon = { Icon(Icons.FolderW500Rounded, contentDescription = null) },
                    label = {
                        Text(
                            stringResource(Res.string.other_folders),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
        if (railExpanded) {
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                WideNavigationRailItem(
                    selected = false,
                    onClick = onSettings,
                    railExpanded = true,
                    colors = folderRailItemColors(),
                    icon = { Icon(Icons.SettingsW500Rounded, contentDescription = null) },
                    label = {
                        Text(
                            stringResource(Res.string.settings),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Medium,
                        )
                    },
                )
            }
        } else {
            HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            WideNavigationRailItem(
                selected = false,
                onClick = onSettings,
                railExpanded = false,
                colors = folderRailItemColors(),
                icon = { Icon(Icons.SettingsW500Rounded, contentDescription = null) },
                label = { Text(stringResource(Res.string.settings), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun folderRailItemColors(): NavigationItemColors {
    val colors = MaterialTheme.colorScheme
    return WideNavigationRailItemDefaults.colors(
        selectedIndicatorColor = colors.primaryContainer,
        selectedIconColor = colors.onPrimaryContainer,
        selectedTextColorStartIconPosition = colors.onPrimaryContainer,
        selectedTextColorTopIconPosition = colors.primary,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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

    WideNavigationRailItem(
        selected = isSelected,
        onClick = { onSelect(folder) },
        railExpanded = railExpanded,
        colors = folderRailItemColors(),
        icon = {
            if (!railExpanded && unread > 0) {
                BadgedBox(
                    badge = {
                        Badge(
                            Modifier.clearAndSetSemantics { contentDescription = unreadLabel },
                            containerColor = if (isSelected) colors.primary else colors.secondaryContainer,
                            contentColor = if (isSelected) colors.onPrimary else colors.onSecondaryContainer,
                        ) { Text(unread.toString()) }
                    },
                ) { Icon(iconVector, contentDescription = null) }
            } else {
                Icon(iconVector, contentDescription = null)
            }
        },
        label = {
            if (railExpanded) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        folderTitle(folder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (isSelected) FontWeight.Bold else null,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (unread > 0) {
                        Badge(
                            Modifier.clearAndSetSemantics { contentDescription = unreadLabel },
                            containerColor = if (isSelected) colors.primary else colors.secondaryContainer,
                            contentColor = if (isSelected) colors.onPrimary else colors.onSecondaryContainer,
                        ) {
                            Text(
                                unread.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            } else {
                Text(
                    folderTitle(folder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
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
