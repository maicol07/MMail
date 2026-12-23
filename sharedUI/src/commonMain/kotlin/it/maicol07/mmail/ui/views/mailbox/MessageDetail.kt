package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.AccountMail
import it.maicol07.mmail.data.Folder
import it.maicol07.mmail.data.InlineImage
import it.maicol07.mmail.data.Mail
import it.maicol07.mmail.data.MailAttachment
import it.maicol07.mmail.data.RenderingOptions
import it.maicol07.mmail.data.movableTo
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.SenderAvatar
import it.maicol07.mmail.ui.components.AttachmentChip
import it.maicol07.mmail.ui.components.AttachmentFileChip
import it.maicol07.mmail.ui.components.MessageBody
import it.maicol07.mmail.ui.components.mailSharedBounds
import it.maicol07.mmail.ui.components.receivedLabel
import org.jetbrains.compose.resources.stringResource

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
fun SharedTransitionScope.MessageDetail(
    item: AccountMail,
    /** The loaded conversation, newest first, including [item]; the others are collapsed. */
    thread: List<Mail>,
    /** The messages that archiving, deleting and restoring affect. */
    movable: List<Mail>,
    /** Matches the shared elements of the list row that contains [item]. */
    transitionKey: String,
    onSelect: (Mail) -> Unit,
    /** Shown while messages of several accounts are listed. */
    accountName: String?,
    onAttachment: () -> Unit,
    visibilityScope: AnimatedVisibilityScope?,
    busy: Boolean,
    /** The offline copy is shown because the message could not be refreshed. */
    outdated: Boolean,
    downloadedBytes: (MailAttachment) -> Long?,
    onOpenAttachment: (MailAttachment) -> Unit,
    onSaveAttachment: (MailAttachment) -> Unit,
    onShareAttachment: (MailAttachment) -> Unit,
    loadInlineImage: suspend (contentId: String) -> InlineImage?,
    onMove: (Folder) -> Unit,
    onReply: () -> Unit,
    onReplyAll: () -> Unit,
    onForward: () -> Unit,
    toolbarAlignment: Alignment,
    renderingDefaults: RenderingOptions = RenderingOptions(),
    unavailableFolders: Set<Folder> = emptySet(),
    contentOptionsOpen: Boolean = false,
    onContentOptionsOpenChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val mail = item.mail
    var images by rememberSaveable(item.key, renderingDefaults.images) { mutableStateOf(renderingDefaults.images) }
    var javaScript by rememberSaveable(item.key, renderingDefaults.javaScript) { mutableStateOf(renderingDefaults.javaScript) }
    var externalStyles by rememberSaveable(item.key, renderingDefaults.externalStyles) { mutableStateOf(renderingDefaults.externalStyles) }
    var plainText by rememberSaveable(item.key) { mutableStateOf(false) }
    val options = RenderingOptions(images, javaScript, externalStyles)
    val horizontalPadding = Modifier.padding(horizontal = 24.dp)
    val html = mail.htmlBody
    val position = thread.indexOfFirst { it.id == mail.id }
    val scrollState = rememberScrollState()
    var messageTop by remember { mutableIntStateOf(0) }
    var scrolledTo by remember { mutableStateOf(item.key) }
    LaunchedEffect(item.key) {
        if (scrolledTo == item.key) return@LaunchedEffect
        scrolledTo = item.key
        // The previous message collapses first.
        withFrameNanos {}
        scrollState.animateScrollTo(messageTop)
    }
    Box(modifier.semantics { paneTitle = mail.subject }) {
        Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scrollState)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Row(horizontalPadding, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MessageLabel(folderTitle(mail.folder))
                    if (mail.hasAttachments) MessageLabel(stringResource(Res.string.attachments))
                }
                Text(
                    mail.subject, style = MaterialTheme.typography.headlineMediumEmphasized, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }.then(horizontalPadding).then(mailSharedBounds(transitionKey to "subject", visibilityScope)),
                )
                thread.take(position).forEach { key(it.id) { CollapsedMessage(it, busy, { onSelect(it) }, horizontalPadding) } }
                Surface(
                    modifier = horizontalPadding.fillMaxWidth().onPlaced { messageTop = it.positionInParent().y.toInt() },
                    shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(Modifier.semantics(mergeDescendants = true) {}.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SenderAvatar(mail.sender, mail.id.hashCode(), mailSharedBounds(transitionKey to "avatar", visibilityScope), address = mail.address)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    mail.sender, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                )
                                Text(receivedLabel(mail.receivedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(mail.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(Res.string.to_recipient, mail.recipient), style = MaterialTheme.typography.bodySmall)
                            if (accountName != null) Text(
                                stringResource(Res.string.account_switcher, accountName),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                }
                if (outdated) {
                    Surface(
                        horizontalPadding.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.CloudOffW500Rounded, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(Res.string.offline_copy), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                AnimatedVisibility(
                    visible = html != null && (!images || !externalStyles),
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                ) {
                    Surface(
                        onClick = { onContentOptionsOpenChange(true) },
                        modifier = horizontalPadding.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.ShieldW500Rounded, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(Res.string.remote_content_blocked), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { images = true; externalStyles = true }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.show_remote_content))
                            }
                        }
                    }
                }
                key(item.key) {
                    MessageBody(
                        mail.body, html, plainText, options, loadInlineImage,
                        Modifier.fillMaxWidth().let { if (html == null || plainText) it.then(horizontalPadding) else it },
                    )
                }
                if (mail.attachments.isNotEmpty()) {
                    Column(horizontalPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        mail.attachments.forEachIndexed { index, file ->
                            AttachmentFileChip(file, busy, downloadedBytes(file), { onOpenAttachment(file) }, { onSaveAttachment(file) }, { onShareAttachment(file) },
                                if (index == 0) mailSharedBounds(transitionKey to "attachment", visibilityScope) else Modifier)
                        }
                    }
                } else if (mail.hasAttachments) {
                    Box(horizontalPadding) {
                        AttachmentChip(stringResource(Res.string.open_attachments), onAttachment, mailSharedBounds(transitionKey to "attachment", visibilityScope))
                    }
                }
                thread.drop(position + 1).forEach { key(it.id) { CollapsedMessage(it, busy, { onSelect(it) }, horizontalPadding) } }
                // Keeps the end of the message clear of the floating toolbar.
                Spacer(Modifier.height(88.dp))
            }
        }
        if (!mail.readOnly) MessageActions(
            mail, movable, unavailableFolders, onMove, onReply, onReplyAll, onForward,
            Modifier.align(toolbarAlignment).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(16.dp),
        )
    }
    if (html != null && contentOptionsOpen) {
        ContentOptionsSheet(
            options = options,
            plainText = plainText,
            onOptionsChange = { images = it.images; javaScript = it.javaScript; externalStyles = it.externalStyles },
            onTogglePlainText = { plainText = !plainText },
            onDismiss = { onContentOptionsOpenChange(false) },
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
private fun ContentOptionsSheet(
    options: RenderingOptions,
    plainText: Boolean,
    onOptionsChange: (RenderingOptions) -> Unit,
    onTogglePlainText: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(Res.string.content_options), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(Res.string.message_content_scope), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            RenderingOptionsControls(options, onOptionsChange, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
            FilledTonalButton(onClick = onTogglePlainText, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (plainText) Res.string.show_html else Res.string.show_plain_text))
            }
        }
    }
}

/** Another message of the conversation; opening it collapses the current one. */
@Composable
private fun CollapsedMessage(mail: Mail, busy: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val unreadLabel = if (mail.unread) stringResource(Res.string.unread) else null
    Surface(onClick, modifier.fillMaxWidth(), enabled = !busy || mail.opened, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SenderAvatar(mail.sender, mail.id.hashCode(), Modifier.semantics { unreadLabel?.let { contentDescription = it } }, address = mail.address)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        mail.sender, style = MaterialTheme.typography.titleSmall, fontWeight = if (mail.unread) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text(
                        receivedLabel(mail.receivedAt), style = MaterialTheme.typography.labelSmall,
                        color = if (mail.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // IMAP summaries have no preview.
                Text(
                    mail.body.replace("\n", " ").ifBlank { mail.subject }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MessageLabel(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun MessageActions(
    mail: Mail, movable: List<Mail>, unavailableFolders: Set<Folder>, onMove: (Folder) -> Unit,
    onReply: () -> Unit, onReplyAll: () -> Unit, onForward: () -> Unit, modifier: Modifier,
) {
    val canReply = mail.folder != Folder.Sent && mail.folder != Folder.Trash
    val actions: @Composable RowScope.() -> Unit = {
        if (movable.movableTo(Folder.Inbox).isNotEmpty()) {
            MailAction(Icons.InboxW500Rounded, stringResource(Res.string.restore), { onMove(Folder.Inbox) })
        } else if (Folder.Archive !in unavailableFolders && movable.movableTo(Folder.Archive).isNotEmpty()) {
            MailAction(Icons.ArchiveW500Rounded, stringResource(Res.string.archive_action), { onMove(Folder.Archive) })
        }
        if (movable.movableTo(Folder.Trash).isNotEmpty() && Folder.Trash !in unavailableFolders) {
            MailAction(Icons.DeleteW500Rounded, stringResource(Res.string.delete_action), { onMove(Folder.Trash) })
        }
        if (canReply) MailAction(Icons.ReplyAllW500Rounded, stringResource(Res.string.reply_all), onReplyAll)
        if (mail.folder != Folder.Drafts) MailAction(Icons.ForwardW500Rounded, stringResource(Res.string.forward), onForward)
    }
    val colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors()
    if (canReply) {
        val replyLabel = stringResource(Res.string.reply)
        HorizontalFloatingToolbar(
            expanded = true, colors = colors, modifier = modifier, content = actions,
            floatingActionButton = {
                FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = onReply) { Icon(Icons.ReplyW500Rounded, replyLabel) }
            },
        )
    } else HorizontalFloatingToolbar(expanded = true, colors = colors, modifier = modifier, content = actions)
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun MessageToolbar(mail: Mail, onBack: () -> Unit, onStar: (() -> Unit)?, onContentOptions: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        MailAction(Icons.ArrowBackW500Rounded, stringResource(Res.string.back), onBack)
        Spacer(Modifier.weight(1f))
        if (onContentOptions != null) {
            MailAction(Icons.TuneW500Rounded, stringResource(Res.string.content_options), onContentOptions)
        }
        if (onStar != null) IconToggleButton(
            checked = mail.starred, onCheckedChange = { onStar() }, shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContentColor = MaterialTheme.colorScheme.tertiary,
            ),
        ) {
            Icon(
                if (mail.starred) Icons.StarW500RoundedFill else Icons.StarW500Rounded,
                // The checked state is announced next to it, so the label must not change with it.
                stringResource(Res.string.starred),
            )
        }
    }
}
