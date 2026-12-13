package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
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
fun FolderNavigation(
    mailbox: MailboxState,
    selected: Folder,
    onSelect: (Folder) -> Unit,
    account: String,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    accounts: List<MailAccount> = emptyList(),
    accountId: String? = null,
    busy: Boolean = false,
    onAccount: (String) -> Unit = {},
    onAddAccount: () -> Unit = {},
) {
    val otherFolders = mailbox.folders.map { it.folder }.filterNot { it in Folder.entries }
    val standardFolders = Folder.entries.filterNot { it in mailbox.unavailableFolders }
    var otherFoldersExpanded by rememberSaveable(accountId) { mutableStateOf(selected !in Folder.entries) }
    Column(modifier.padding(horizontal = 16.dp, vertical = 24.dp).verticalScroll(rememberScrollState())
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
            Icon(Icons.MailW500Rounded, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(32.dp))
        AccountHeader(account, accounts, accountId, busy, onAccount, onAddAccount)
        Text(
            stringResource(Res.string.personal_mail), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
        )
        SegmentedListLayout {
            standardFolders.forEachIndexed { index, folder ->
                FolderItem(mailbox, folder, selected, onSelect, index, standardFolders.size)
            }
        }
        if (otherFolders.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            val stateLabel = stringResource(if (otherFoldersExpanded) Res.string.expanded else Res.string.collapsed)
            val rotation by animateFloatAsState(if (otherFoldersExpanded) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec())
            SegmentedListLayout {
                ListItem(
                    onClick = { otherFoldersExpanded = !otherFoldersExpanded },
                    modifier = Modifier.semantics { stateDescription = stateLabel },
                    shapes = ListItemDefaults.expressiveSegmentedShapes(0, if (otherFoldersExpanded) otherFolders.size + 1 else 1),
                    colors = ListItemDefaults.segmentedColors(),
                    leadingContent = { Icon(Icons.FolderW500Rounded, null) },
                    trailingContent = { Icon(Icons.ExpandMoreW500Rounded, null, Modifier.rotate(rotation)) },
                ) { Text(stringResource(Res.string.other_folders)) }
                AnimatedVisibility(
                    visible = otherFoldersExpanded,
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                ) {
                    SegmentedListLayout {
                        otherFolders.forEachIndexed { index, folder ->
                            FolderItem(mailbox, folder, selected, onSelect, index + 1, otherFolders.size + 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        ListItem(
            onClick = onSettings,
            shapes = ListItemDefaults.expressiveSegmentedShapes(0, 1), colors = ListItemDefaults.segmentedColors(),
            leadingContent = { Icon(Icons.SettingsW500Rounded, null) },
        ) { Text(stringResource(Res.string.settings)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FolderItem(mailbox: MailboxState, folder: Folder, selected: Folder, onSelect: (Folder) -> Unit, index: Int, count: Int) {
    val unread = mailbox.folders.find { it.folder == folder }?.unreadCount ?: mailbox.messagesIn(folder, "", MailFilter.Unread).size
    val isSelected = selected == folder
    val colors = MaterialTheme.colorScheme
    ListItem(
        selected = isSelected, onClick = { onSelect(folder) },
        shapes = ListItemDefaults.expressiveSegmentedShapes(index, count).copy(selectedShape = CircleShape),
        colors = ListItemDefaults.segmentedColors(
            selectedContainerColor = colors.primaryContainer, selectedContentColor = colors.onPrimaryContainer,
            selectedLeadingContentColor = colors.onPrimaryContainer, selectedTrailingContentColor = colors.onPrimaryContainer,
        ),
        leadingContent = {
            Icon(when (folder) {
                Folder.Inbox -> Icons.InboxW500Rounded
                Folder.Starred -> Icons.StarW500Rounded
                Folder.Sent -> Icons.SendW500Rounded
                Folder.Drafts -> Icons.DraftW500Rounded
                Folder.Archive -> Icons.ArchiveW500Rounded
                Folder.Trash -> Icons.DeleteW500Rounded
                Folder.Junk -> Icons.ReportW500Rounded
                else -> Icons.FolderW500Rounded
            }, null)
        },
        trailingContent = {
            if (unread > 0) Badge(
                containerColor = if (isSelected) colors.primary else colors.secondaryContainer,
                contentColor = if (isSelected) colors.onPrimary else colors.onSecondaryContainer,
            ) { Text(unread.toString(), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 4.dp)) }
        },
    ) { Text(folderTitle(folder), fontWeight = if (isSelected) FontWeight.Bold else null) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AccountHeader(
    account: String, accounts: List<MailAccount>, accountId: String?, busy: Boolean,
    onAccount: (String) -> Unit, onAddAccount: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SenderAvatar(account, 0, address = account, owner = true, shape = RoundedCornerShape(20.dp), size = 64.dp)
                Column(Modifier.weight(1f)) {
                    Text(account, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    accounts.find { it.id == accountId }?.let { Text(it.provider.name, style = MaterialTheme.typography.labelMedium) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                accounts.filter { it.id != accountId }.forEach { item ->
                    val label = stringResource(Res.string.switch_to_account, item.address)
                    // Initials only: the owner photo endpoint belongs to the active account, not to this one.
                    Surface(
                        onClick = { onAccount(item.id) }, enabled = !busy, shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest, contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(item.address.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                OutlinedIconButton(
                    onClick = onAddAccount, enabled = !busy, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onPrimaryContainer),
                ) { Icon(Icons.AddW500Rounded, stringResource(Res.string.add_account)) }
            }
        }
    }
}
