package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.MailAction
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Replaces the list or message bar while [rows] are selected; null actions do not apply to them. */
@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
internal fun SelectionBar(
    rows: List<Conversation>, onClear: () -> Unit, onSelectAll: () -> Unit,
    onArchive: (() -> Unit)?, onTrash: (() -> Unit)?, onMove: (() -> Unit)?,
    onRead: (Boolean) -> Unit, onStar: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val description = pluralStringResource(Res.plurals.selected_count, rows.size, rows.size)
    TopAppBar(
        expandedHeight = 72.dp,
        windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        navigationIcon = { MailAction(Icons.CloseW500Rounded, stringResource(Res.string.clear_selection), onClear) },
        title = { Text("${rows.size}", maxLines = 1, modifier = Modifier.semantics { contentDescription = description; liveRegion = LiveRegionMode.Polite }) },
        actions = {
            if (onArchive != null) MailAction(Icons.ArchiveW500Rounded, stringResource(Res.string.archive_action), onArchive)
            if (onTrash != null) MailAction(Icons.DeleteW500Rounded, stringResource(Res.string.delete_action), onTrash)
            if (rows.any { it.unread }) MailAction(Icons.MarkEmailReadW500Rounded, stringResource(Res.string.mark_read_action), { onRead(true) })
            else MailAction(Icons.MarkEmailUnreadW500Rounded, stringResource(Res.string.mark_unread_action), { onRead(false) })
            Box {
                MailAction(Icons.MoreVertW500Rounded, stringResource(Res.string.more_actions), { expanded = true })
                DropdownMenuPopup(expanded, onDismissRequest = { expanded = false }) {
                    val starred = rows.all { it.shown.mail.starred }
                    val groups = listOf(
                        listOf(Res.string.select_all to onSelectAll),
                        listOfNotNull(
                            onMove?.let { Res.string.move_action to it },
                            (if (starred) Res.string.remove_star else Res.string.add_star) to { onStar(!starred) },
                        ),
                    )
                    groups.forEachIndexed { groupIndex, items ->
                        if (groupIndex > 0) Spacer(Modifier.height(MenuDefaults.GroupSpacing))
                        DropdownMenuGroup(shapes = MenuDefaults.groupShape(groupIndex, groups.size)) {
                            items.forEachIndexed { index, (label, action) ->
                                DropdownMenuItem(
                                    onClick = { expanded = false; action() },
                                    text = { Text(stringResource(label)) },
                                    shape = MenuDefaults.itemShape(index, items.size).shape,
                                )
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun MoveSheet(destinations: List<Folder>, onMove: (Folder) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(stringResource(Res.string.move_to), Modifier.semantics { heading() }.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.headlineSmall)
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(destinations, key = { it.id }) { folder ->
                Text(
                    folderTitle(folder), style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onMove(folder) }.padding(horizontal = 24.dp, vertical = 16.dp),
                )
            }
        }
    }
}

/** Says which messages a bulk action left unchanged and why. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun BulkFailureSheet(failures: List<BulkFailure>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(Res.string.bulk_failed), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(failures, key = { it.item.key }) { (item, failure) ->
                    Column(Modifier.semantics(mergeDescendants = true) {}) {
                        Text(item.mail.subject.ifBlank { item.mail.sender }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(failure?.title ?: Res.string.bulk_not_attempted),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.close)) }
        }
    }
}
