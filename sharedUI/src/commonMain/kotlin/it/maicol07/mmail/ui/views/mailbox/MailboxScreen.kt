package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.PlatformBackHandler
import it.maicol07.mmail.rememberAttachmentSavePicker
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.ErrorCard
import it.maicol07.mmail.ui.components.MailAction
import it.maicol07.mmail.ui.components.WithAccountAvatars
import it.maicol07.mmail.ui.components.expressiveFadeThrough
import it.maicol07.mmail.ui.components.expressiveSharedAxisX
import it.maicol07.mmail.ui.components.receivedLabel
import it.maicol07.mmail.ui.views.onboarding.OnboardingScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// Inside the scrollable rail a quick tap starts the ripple on release; collapsing at once hides it.
private val RailRippleDelay = 80.milliseconds

private val attachmentsSaver = listSaver<List<OutgoingAttachment>, String>(
    save = { files -> files.flatMap { listOf(it.uri, it.name, it.contentType, it.size?.toString().orEmpty()) } },
    restore = { values -> values.chunked(4).map { (uri, name, type, size) -> OutgoingAttachment(uri, name, type, size.toLongOrNull()) } },
)

// Android limits the whole saved instance state to about 1 MB, which a quoted newsletter can exceed.
private const val MAX_SAVED_HTML = 50_000

private fun draftSaver(storage: ComposerStorage, accountId: () -> String) = listSaver<Draft, String?>(
    save = { draft ->
        val html = draft.htmlBody
        val key = if (html != null && html.length > MAX_SAVED_HTML) storage.stash(accountId(), html) else null
        listOf(draft.recipient, draft.subject, draft.body, draft.cc, draft.bcc, draft.source?.id, draft.source?.kind?.name, html.takeIf { key == null }, key, accountId())
    },
    restore = { values ->
        Draft(
            values[0]!!, values[1]!!, values[2]!!, values[5]?.let { DraftSource(it, DraftKind.valueOf(values[6]!!)) }, values[3]!!, values[4]!!,
            htmlBody = values[7] ?: values[8]?.let { storage.unstash(values[9]!!, it) },
        )
    },
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MailboxScreen(
    viewModel: MailboxViewModel, renderingPreferences: RenderingPreferences, composerStorage: ComposerStorage, onSettings: () -> Unit, onAddAccount: (() -> Unit)? = null,
    registry: ProviderRegistry? = null,
    shownViews: ShownViews,
    openRequest: MessageTarget? = null, onOpenRequestHandled: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsState()
    val account = state.account
    val allAccounts = state.allAccounts
    val merged = remember(state.mailboxes, state.accounts, state.viewId, state.stalled) {
        MergedMailbox(
            state.shownAccountIds.mapNotNull { id -> state.mailboxes[id]?.let { id to it } }.toMap(), if (allAccounts) state.stalled else emptySet(),
        )
    }
    val currentMerged by rememberUpdatedState(merged)
    val threaded = renderingPreferences.options.conversations
    val accountNames = if (allAccounts) state.accounts.associate { it.id to it.address } else emptyMap()
    val busy = state.busy
    val failure = state.failure
    var folderId by rememberSaveable { mutableStateOf(Folder.Inbox.id) }
    val folder = Folder(folderId)
    var filter by rememberSaveable { mutableStateOf(MailFilter.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var contentOptionsOpen by rememberSaveable(selectedKey) { mutableStateOf(false) }
    var composing by rememberSaveable { mutableStateOf(false) }
    /** Who sends the composed message while all accounts are shown. */
    var composedFrom by rememberSaveable { mutableStateOf<String?>(null) }
    val fromId = composedFrom.takeIf { allAccounts } ?: state.accountId
    val fromProvider = viewModel.providerOf(fromId)
    val currentFromId by rememberUpdatedState(fromId)
    var draft by rememberSaveable(stateSaver = remember(composerStorage) { draftSaver(composerStorage) { currentFromId.orEmpty() } }) { mutableStateOf(Draft()) }
    // The signature a composition starts with does not count as written text.
    var insertedBody by rememberSaveable { mutableStateOf("") }
    var attachments by rememberSaveable(stateSaver = attachmentsSaver) { mutableStateOf(emptyList()) }
    // Survives process death so autosaves keep updating the same server draft.
    var draftId by rememberSaveable { mutableStateOf<String?>(null) }
    val railState = rememberWideNavigationRailState(WideNavigationRailValue.Collapsed)
    val permanentRailState = rememberWideNavigationRailState(WideNavigationRailValue.Expanded)
    var accountSwitcherOpen by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(railState.targetValue) {
        if (railState.targetValue == WideNavigationRailValue.Expanded) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val perform: (suspend () -> Unit) -> Unit = viewModel::perform
    val savePicker = rememberAttachmentSavePicker(viewModel::finishAttachmentSave)
    val saveAttachment: (String?, Mail, MailAttachment) -> Unit = { owner, mail, file ->
        perform { viewModel.onAccount(owner) { viewModel.prepareAttachmentSave(mail, file) }; savePicker(file) }
    }
    val written = !draft.isUntouched(insertedBody)
    val composed = written || attachments.isNotEmpty()
    LaunchedEffect(state.draftId) { state.draftId?.let { draftId = it } }
    val ended = state.endedComposition?.takeIf { it.viewId == state.viewId }
    LaunchedEffect(state.viewId) { if (ended == null) draftId?.let { viewModel.restoreDraft(it, fromId) } }
    val withContent: Draft.(String?, Quote?) -> Draft = { from, quote ->
        withContent(renderingPreferences.options.htmlComposer, composerStorage.signature(from), quote = quote)
    }
    val startDraft: (String?, Draft) -> Unit = { from, content ->
        viewModel.newDraft()
        draftId = null
        composedFrom = from
        draft = content
        insertedBody = if (content.source?.kind == DraftKind.Forward) "" else content.body
    }
    val clearComposer: () -> Unit = {
        composing = false
        draft = Draft()
        attachments = emptyList()
        draftId = null
        composedFrom = null
        insertedBody = ""
    }
    // A message cannot be sent from an account that was removed meanwhile.
    LaunchedEffect(state.accounts) {
        if (allAccounts && composedFrom != null && state.accounts.none { it.id == composedFrom }) {
            clearComposer()
            viewModel.newDraft()
        }
    }
    LaunchedEffect(composing, draft) {
        if (!composing || !written) return@LaunchedEffect
        delay(2_000)
        viewModel.autosave(draft, fromId)
    }
    // While all accounts are shown, load failures only stop the account they belong to.
    val loadFailed = !allAccounts && failure != null
    LaunchedEffect(folder, busy) {
        if (!busy && !loadFailed) viewModel.performOnEach(merged.toLoad(folder)) { viewModel.loadFolder(folder) }
    }
    LaunchedEffect(openRequest) {
        val target = openRequest ?: return@LaunchedEffect
        onOpenRequestHandled()
        folderId = Folder.Inbox.id
        filter = MailFilter.All
        query = ""
        viewModel.select(emptySet())
        perform {
            viewModel.onAccount(target.accountId) { viewModel.readMessage(target.messageId) { selectedKey = messageKey(target.accountId, target.messageId) } }
        }
    }
    // Background sync may have changed the server while the app was away; the first resume is covered by startup.
    var resumedOnce by remember { mutableStateOf(false) }
    val signedIn by rememberUpdatedState(account != null)
    LifecycleResumeEffect(Unit) {
        if (resumedOnce && signedIn) viewModel.performOnEach(state.shownAccountIds) { viewModel.syncChanges() }
        resumedOnce = true
        onPauseOrDispose {}
    }
    // Each view has its own screen, so the list fades in here after a switch.
    val listEntrance = remember { Animatable(if (shownViews.list.let { it == null || it == state.viewId }) 1f else 0f) }
    val entranceSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(Unit) {
        shownViews.list = state.viewId
        listEntrance.animateTo(1f, entranceSpec)
    }
    val listScrollState = rememberLazyListState()
    val searchBarScrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    LaunchedEffect(folder, filter, query) {
        listScrollState.scrollToItem(0)
        searchBarScrollBehavior.state.heightOffset = 0f
        searchBarScrollBehavior.state.contentOffset = 0f
    }
    LaunchedEffect(selectedKey) {
        if (selectedKey == null) {
            searchBarScrollBehavior.state.heightOffset = 0f
        }
    }

    run {
        if (!state.restored) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            return@run
        }
        if (account == null) {
            OnboardingScreen(
                busy = busy, failure = failure, onDismissFailure = viewModel::dismissFailure,
                configured = registry?.providers?.any { it.configured } ?: viewModel.provider.configured,
                onAddAccount = onAddAccount, onLegacySignIn = { viewModel.performExclusive { viewModel.signIn() } },
            )
            return@run
        }
        val archived = stringResource(Res.string.archived)
        val trashed = stringResource(Res.string.trashed)
        val restored = stringResource(Res.string.restored)
        val undo = stringResource(Res.string.undo)
        val sentNotice = stringResource(Res.string.message_sent)
        val draftResumed = stringResource(Res.string.draft_resumed)
        val draftDiscarded = stringResource(Res.string.draft_discarded)
        LaunchedEffect(ended) {
            if (ended == null) return@LaunchedEffect
            clearComposer()
            viewModel.composerCleared()
            scope.launch {
                snackbar.showSnackbar(when (ended.end) {
                    CompositionEnd.Sent -> sentNotice
                    CompositionEnd.Discarded -> draftDiscarded
                })
            }
        }
        val conversations = remember(merged, folder, query, filter, threaded) { merged.conversationsIn(folder, query, filter, threaded) }
        val selected = merged.find(selectedKey)
        // Message actions run on the account that owns the message, not on the selected one.
        val performOn: (AccountMail, suspend () -> Unit) -> Unit = { item, operation -> perform { viewModel.onAccount(item.accountId, operation) } }
        val toggleStar: (AccountMail) -> Unit = { item ->
            performOn(item) { viewModel.toggleStar(item.mail.id) }
        }
        val selectFolder: (Folder) -> Unit = {
            folderId = it.id
            filter = MailFilter.All
            selectedKey = null
            viewModel.select(emptySet())
            scope.launch { delay(RailRippleDelay); railState.collapse() }
            val accounts = state.shownAccountIds.filter { id -> !allAccounts || it !in merged.mailbox(id).unavailableFolders }
            viewModel.performOnEach(accounts) { _ -> viewModel.loadFolder(it) }
        }
        val openSettings: () -> Unit = {
            scope.launch { delay(RailRippleDelay); railState.snapTo(WideNavigationRailValue.Collapsed); onSettings() }
        }
        val selectAccount: (String) -> Unit = { id ->
            accountSwitcherOpen = false
            perform { if (id == ALL_ACCOUNTS) viewModel.selectAllAccounts() else viewModel.selectAccount(id) }
        }
        val moveMail: (AccountMail, List<Mail>, Folder) -> Unit = { item, mails, destination ->
            performOn(item) {
                val moved = mutableListOf<Mail>()
                try {
                    mails.movableTo(destination).forEach { viewModel.move(it.id, destination); moved += it }
                } finally {
                    // After a failure, the messages already moved can still be restored.
                    if (moved.isNotEmpty()) {
                        if (currentMerged.find(selectedKey)?.rowKey(threaded) == item.rowKey(threaded)) selectedKey = null
                        scope.launch {
                            val result = snackbar.showSnackbar(
                                when (destination) {
                                    Folder.Archive -> archived
                                    Folder.Trash -> trashed
                                    else -> restored
                                }, actionLabel = undo,
                            )
                            if (result == SnackbarResult.ActionPerformed) performOn(item) {
                                moved.forEach { viewModel.move(it.id, it.folder) }
                            }
                        }
                    }
                }
            }
        }
        val swipeMail: (SwipeAction, Conversation) -> Unit = { action, conversation ->
            val item = conversation.shown
            when (action) {
                SwipeAction.None -> Unit
                SwipeAction.Archive -> moveMail(item, conversation.messages, Folder.Archive)
                SwipeAction.Delete -> moveMail(item, conversation.messages, Folder.Trash)
                SwipeAction.ToggleStar -> toggleStar(item)
                SwipeAction.ToggleRead -> performOn(item) {
                    if (conversation.unread) conversation.messages.filter { it.unread && !it.readOnly }.forEach { viewModel.setRead(it.id, true) }
                    else {
                        // Only the newest message becomes unread. An open one is marked as read again, so this closes it.
                        viewModel.setRead(item.mail.id, false)
                        if (selectedKey == item.key) selectedKey = null
                    }
                }
            }
        }
        val checked = remember(conversations, state.selection) { conversations.filter { it.key in state.selection } }
        var choosingDestination by remember { mutableStateOf(false) }
        // The selection ends at once so an action cannot be repeated by mistake; the rows that failed are selected again.
        val performBulk: (List<AccountMail>, (List<AccountMail>) -> Unit, suspend (Mail) -> Unit) -> Unit = { items, onChanged, action ->
            val actedFolder = folder
            viewModel.select(emptySet())
            viewModel.performBulk(items, { changed, failed ->
                if (failed.isNotEmpty() && folderId == actedFolder.id) viewModel.select(viewModel.uiState.value.selection + failed.map { it.rowKey(threaded) })
                if (changed.isNotEmpty()) onChanged(changed)
            }, action)
        }
        val moveChecked: (Folder) -> Unit = { destination ->
            val items = checked.flatMap { row -> row.messagesToMove(destination).map { AccountMail(row.shown.accountId, it) } }
            performBulk(items, { moved ->
                if (currentMerged.find(selectedKey)?.rowKey(threaded) in moved.map { it.rowKey(threaded) }) selectedKey = null
                scope.launch {
                    val message = getPluralString(Res.plurals.messages_moved, moved.size, moved.size)
                    if (snackbar.showSnackbar(message, actionLabel = undo) == SnackbarResult.ActionPerformed) {
                        viewModel.performBulk(moved, { _, _ -> }) { viewModel.move(it.id, it.folder) }
                    }
                }
            }) { viewModel.move(it.id, destination) }
        }
        val setCheckedRead: (Boolean) -> Unit = { read ->
            // As for a single row, only the newest message of a conversation becomes unread.
            val items = checked.flatMap { row ->
                if (read) row.messages.filter { it.unread && !it.readOnly }.map { AccountMail(row.shown.accountId, it) } else listOf(row.shown)
            }
            performBulk(items, { changed -> if (!read && changed.any { it.key == selectedKey }) selectedKey = null }) { viewModel.setRead(it.id, read) }
        }
        val reply: (AccountMail) -> Unit = { item ->
            val mail = item.mail
            if (!composed) {
                startDraft(item.accountId, Draft(mail.address, mail.replySubject(), source = DraftSource(mail.id, DraftKind.Reply)).withContent(item.accountId, null))
            } else scope.launch { snackbar.showSnackbar(draftResumed) }
            composing = true
        }
        // Copies are not cached and the cached body may be a preview, so the message is loaded again first.
        val composeFrom: (AccountMail, suspend (Mail) -> Draft) -> Unit = { item, content ->
            if (composed) {
                scope.launch { snackbar.showSnackbar(draftResumed) }
                composing = true
            } else performOn(item) {
                val prepared = content(viewModel.openMessage(item.mail))
                // The composer may have been opened meanwhile.
                if (!composing) {
                    startDraft(item.accountId, prepared)
                    composing = true
                }
            }
        }
        val replyAll: (AccountMail) -> Unit = { item ->
            composeFrom(item) { full ->
                val (to, copies) = full.replyAllRecipients(accountNames[item.accountId] ?: account)
                Draft(to, full.replySubject(), source = DraftSource(full.id, DraftKind.ReplyAll), cc = copies).withContent(item.accountId, null)
            }
        }
        val forward: (AccountMail) -> Unit = { item ->
            composeFrom(item) { full ->
                val quote = if (viewModel.providerOf(item.accountId).forwardedContent == ForwardedContent.ByServer) null else {
                    val header = getString(
                        Res.string.forwarded_message, "${full.sender} <${full.address}>", receivedLabel(full.receivedAt), full.subject, full.recipient,
                    ) + "\n\n"
                    val html = withContext(Dispatchers.Default) { full.htmlBody?.let(::quotableHtml) ?: textToHtml(full.body) }
                    Quote(header + full.body, textToHtml(header) + html)
                }
                Draft(subject = full.forwardSubject(), source = DraftSource(full.id, DraftKind.Forward)).withContent(item.accountId, quote)
            }
        }
        val changeSender: (String) -> Unit = { id ->
            viewModel.newDraft()
            // Text already written stays as it is, including the previous signature.
            if (Draft(body = draft.body).isUntouched(insertedBody)) {
                val content = Draft().withContent(id, null)
                draft = draft.copy(body = content.body, htmlBody = content.htmlBody)
                insertedBody = content.body
            }
            composedFrom = id
        }
        val addAccount: () -> Unit = {
            accountSwitcherOpen = false
            if (onAddAccount != null) onAddAccount() else viewModel.performExclusive { viewModel.signIn() }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val permanentNavigation = maxWidth >= 1200.dp
            val twoPanes = maxWidth >= 840.dp
            // In a compact window an open message covers the list and its selection.
            val selecting = checked.isNotEmpty() && (selected == null || twoPanes)
            PlatformBackHandler(!composing && selected != null && !twoPanes) { selectedKey = null }
            PlatformBackHandler(!composing && selecting) { viewModel.select(emptySet()) }
            Row(Modifier.fillMaxSize()) {
                FolderNavigationRail(
                    mailbox = if (allAccounts) remember(merged) { merged.folderSummary() } else state.mailbox,
                    selected = folder,
                    onSelect = selectFolder,
                    onSettings = openSettings,
                    railState = if (permanentNavigation) permanentRailState else railState,
                    permanent = permanentNavigation,
                    hideOnCollapse = !twoPanes,
                    account = if (allAccounts) stringResource(Res.string.all_accounts) else account,
                    accountId = state.viewId,
                )
                Scaffold(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    containerColor = MaterialTheme.colorScheme.surface,
                    snackbarHost = { SnackbarHost(snackbar) },
                    floatingActionButton = {
                        if (!selecting && (selected == null || twoPanes)) {
                            MediumExtendedFloatingActionButton(
                                onClick = { if (!composed) startDraft(state.accountId, Draft().withContent(state.accountId, null)); composing = true },
                                // The button hides its text from screen readers, so the icon carries the label.
                                icon = { Icon(Icons.EditW500Rounded, stringResource(Res.string.compose)) },
                                text = { Text(stringResource(Res.string.compose)) },
                            )
                        }
                    },
                ) { padding ->
                    val layoutDirection = LocalLayoutDirection.current
                    val contentPadding = PaddingValues(
                        start = padding.calculateStartPadding(layoutDirection),
                        top = padding.calculateTopPadding(),
                        end = padding.calculateEndPadding(layoutDirection),
                    )
                    Column(
                        Modifier.fillMaxSize().padding(contentPadding).consumeWindowInsets(contentPadding).let {
                            if (selected == null && !selecting) it.nestedScroll(searchBarScrollBehavior.nestedScrollConnection) else it
                        },
                    ) {
                        if (selecting) {
                            val canMove: (Folder) -> Boolean = { destination ->
                                checked.all { destination !in merged.mailbox(it.shown.accountId).unavailableFolders }
                            }
                            SelectionBar(
                                checked,
                                onClear = { viewModel.select(emptySet()) },
                                onSelectAll = { viewModel.select(conversations.filterNot { it.shown.mail.readOnly }.mapTo(mutableSetOf()) { it.key }) },
                                onArchive = { moveChecked(Folder.Archive) }.takeIf {
                                    canMove(Folder.Archive) && checked.any { merged.mailbox(it.shown.accountId).canSwipe(SwipeAction.Archive, it.shown.mail) }
                                },
                                onTrash = { moveChecked(Folder.Trash) }.takeIf {
                                    canMove(Folder.Trash) && checked.any { merged.mailbox(it.shown.accountId).canSwipe(SwipeAction.Delete, it.shown.mail) }
                                },
                                // Folders belong to one account.
                                onMove = { choosingDestination = true }.takeIf { checked.distinctBy { it.shown.accountId }.size == 1 },
                                onRead = setCheckedRead,
                                onStar = { starred -> performBulk(checked.map { it.shown }.filter { it.mail.starred != starred }, {}) { viewModel.setStarred(it.id, starred) } },
                            )
                        } else if (selected != null) {
                            MessageToolbar(
                                selected.mail,
                                onBack = { selectedKey = null },
                                onStar = { toggleStar(selected) }.takeUnless { selected.mail.readOnly },
                                onContentOptions = { contentOptionsOpen = true }.takeIf { selected.mail.htmlBody != null },
                            )
                        } else {
                            // AppBarWithSearch disables the soft keyboard unless paired with an expanded search view;
                            // TopAppBar keeps enterAlways scroll behavior while letting the in-place field open the keyboard.
                            TopAppBar(
                                expandedHeight = 72.dp,
                                scrollBehavior = searchBarScrollBehavior,
                                windowInsets = WindowInsets(0),
                                navigationIcon = {
                                    if (!twoPanes) {
                                        MailAction(Icons.MenuW500Rounded, stringResource(Res.string.menu), {
                                            focusManager.clearFocus()
                                            keyboardController?.hide()
                                            scope.launch { railState.expand() }
                                        })
                                    }
                                },
                                title = {
                                    ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                                        Surface(
                                            shape = SearchBarDefaults.inputFieldShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                                        ) {
                                            SearchBarDefaults.InputField(
                                                query = query, onQueryChange = { query = it },
                                                onSearch = {
                                                    focusManager.clearFocus()
                                                    keyboardController?.hide()
                                                    val accounts = state.shownAccountIds.filter { id -> !allAccounts || folder !in merged.mailbox(id).unavailableFolders }
                                                    viewModel.performOnEach(accounts) { _ -> viewModel.search(folder, it) }
                                                },
                                                // The list filters in place, so the field never expands into a search view.
                                                expanded = false, onExpandedChange = {},
                                                placeholder = {
                                                    Text(
                                                        stringResource(Res.string.search_in_folder, folderTitle(folder)),
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                                leadingIcon = { Icon(Icons.SearchW500Rounded, null) },
                                                trailingIcon = if (query.isNotEmpty()) ({
                                                    MailAction(Icons.CloseW500Rounded, stringResource(Res.string.clear_search), { query = "" })
                                                }) else null,
                                            )
                                        }
                                    }
                                },
                                actions = {
                                    AccountSwitcherButton(
                                        account = if (allAccounts) stringResource(Res.string.all_accounts) else account,
                                        accounts = state.accounts,
                                        viewId = state.viewId,
                                        shownViews = shownViews,
                                        busy = busy,
                                        onClick = {
                                            focusManager.clearFocus()
                                            keyboardController?.hide()
                                            accountSwitcherOpen = true
                                        },
                                        onQuickSwitch = selectAccount,
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                },
                            )
                        }
                            val errorCard: @Composable (String?, MailFailure, () -> Unit) -> Unit = { address, error, onDismiss ->
                                ErrorCard(
                                    listOfNotNull(address, stringResource(error.title)).joinToString(": "), onDismiss, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    action = if (error == MailFailure.Authentication) {
                                        {
                                            TextButton(onClick = {
                                                if (onAddAccount != null) onAddAccount() else viewModel.performExclusive { viewModel.signIn() }
                                            }, shapes = ButtonDefaults.shapes(), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                                                Text(stringResource(Res.string.connect_account))
                                            }
                                        }
                                    } else null,
                                )
                            }
                            failure?.let { errorCard(null, it, viewModel::dismissFailure) }
                            if (allAccounts) state.accountFailures.forEach { (id, error) ->
                                errorCard(accountNames[id], error) { viewModel.dismissAccountFailure(id) }
                            }
                            // Read after the compose button and the snackbar, which the paged list would otherwise put out of reach.
                            Box(Modifier.weight(1f).fillMaxWidth().semantics { isTraversalGroup = true; traversalIndex = 1f }.graphicsLayer {
                                alpha = listEntrance.value
                                scaleX = 0.97f + 0.03f * listEntrance.value
                                scaleY = scaleX
                            }) {
                            SharedTransitionLayout(Modifier.fillMaxSize().padding(end = if (twoPanes) 16.dp else 0.dp)) {
                                val motionScheme = MaterialTheme.motionScheme
                                var zIndexCounter by remember { mutableFloatStateOf(0f) }
                                val targetZIndex = remember(selectedKey) { ++zIndexCounter }
                                val transition = updateTransition(selectedKey, label = "Mail navigation")
                                // Mark read after opening so unread filtering does not remove the shared source mid-transition.
                                LaunchedEffect(transition.currentState, busy) {
                                    if (busy || failure != null || transition.currentState in state.outdated) return@LaunchedEffect
                                    selected?.takeIf { it.key == transition.currentState && it.mail.unread && !it.mail.readOnly }?.let { item ->
                                        performOn(item) { viewModel.setRead(item.mail.id, true) }
                                    }
                                }
                                val listContent: @Composable (AnimatedVisibilityScope?, Modifier) -> Unit = { visibilityScope, modifier ->
                                    MessageList(
                                        conversations, folder, filter, query, if (twoPanes) selected?.rowKey(threaded) else null,
                                        checkedKeys = checked.mapTo(mutableSetOf()) { it.key },
                                        onCheck = { row -> viewModel.select(checked.mapTo(mutableSetOf()) { it.key }.apply { if (!add(row.key)) remove(row.key) }) },
                                        accountNames = accountNames,
                                        onOpen = { item ->
                                            val openingFolder = folder
                                            if (folder == Folder.Drafts && viewModel.providerOf(item.accountId).savesDrafts && !item.mail.readOnly) {
                                                if (composed) {
                                                    scope.launch { snackbar.showSnackbar(draftResumed) }
                                                    composing = true
                                                } else performOn(item) {
                                                    val resumed = viewModel.resumeDraft(item.mail)
                                                    composedFrom = item.accountId
                                                    draft = resumed.toDraft()
                                                    insertedBody = ""
                                                    composing = true
                                                }
                                            } else {
                                                // A copy opened before shows at once and is refreshed behind queued operations.
                                                if (item.mail.opened) selectedKey = item.key
                                                performOn(item) {
                                                    viewModel.readMessage(item.mail)
                                                    if (!item.mail.opened && folder == openingFolder) selectedKey = item.key
                                                }
                                            }
                                        },
                                        onStar = toggleStar,
                                        onAttachment = { item -> performOn(item) { viewModel.openAttachments(item.mail) } },
                                        onFilter = { filter = it; selectedKey = null; viewModel.select(emptySet()) },
                                        swipeLeft = renderingPreferences.options.swipeLeft, swipeRight = renderingPreferences.options.swipeRight,
                                        canSwipe = { action, row -> checked.isEmpty() && merged.mailbox(row.shown.accountId).canSwipe(action, row.shown.mail) }, onSwipe = swipeMail,
                                        hasMore = merged.withMore(folder, query).isNotEmpty(), loading = busy, loadFailed = loadFailed,
                                        onRefresh = {
                                            viewModel.performOnEach(state.shownAccountIds) { id ->
                                                val open = selected?.takeIf { it.accountId == id }
                                                if (viewModel.reload(folder, open?.mail?.id) == null && open != null && selectedKey == open.key) selectedKey = null
                                            }
                                        },
                                        onLoadMore = {
                                            viewModel.performOnEach(merged.withMore(folder, query)) {
                                                if (viewModel.mailbox.searchFor(folder, query) != null) viewModel.searchMore(folder, query) else viewModel.loadMore(folder)
                                            }
                                        },
                                        scrollState = listScrollState, visibilityScope = visibilityScope, modifier = modifier,
                                    )
                                }
                                Row(Modifier.fillMaxSize()) {
                                    if (twoPanes) listContent(null, Modifier.width(380.dp).fillMaxHeight())
                                    transition.AnimatedContent(
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                        // Another message of the same conversation opens in place.
                                        contentKey = { key -> merged.find(key)?.rowKey(threaded) ?: key },
                                        transitionSpec = {
                                            (if (twoPanes) {
                                                expressiveFadeThrough(motionScheme, targetContentZIndex = targetZIndex)
                                            } else {
                                                expressiveSharedAxisX(
                                                    motionScheme, layoutDirection,
                                                    forward = targetState != null, slideFraction = 0.16f,
                                                    targetContentZIndex = targetZIndex,
                                                )
                                            }).using(null)
                                        },
                                    ) { key ->
                                        val item = merged.find(key)
                                        if (!twoPanes && item == null) {
                                            listContent(this, Modifier.fillMaxSize())
                                        } else if (item != null) {
                                            val mail = item.mail
                                            val owner = merged.mailbox(item.accountId)
                                            val movable = merged.conversationIn(folder, item, threaded)
                                            CompositionLocalProvider(LocalAccountFolders provides owner.folders) { WithAccountAvatars(item.accountId) {
                                                MessageDetail(
                                                    item, merged.thread(item, threaded), movable, item.rowKey(threaded),
                                                    onSelect = { other ->
                                                        if (other.opened) selectedKey = messageKey(item.accountId, other.id)
                                                        performOn(item) {
                                                            viewModel.readMessage(other)
                                                            if (!other.opened && selectedKey == item.key) selectedKey = messageKey(item.accountId, other.id)
                                                        }
                                                    },
                                                    accountName = accountNames[item.accountId],
                                                    onAttachment = { performOn(item) { viewModel.openAttachments(mail) } },
                                                    visibilityScope = if (twoPanes) null else this,
                                                    busy = busy, outdated = item.key in state.outdated,
                                                    downloadedBytes = { file -> state.download?.takeIf { it.accountId == item.accountId }?.bytesFor(mail, file) },
                                                    onOpenAttachment = { file -> performOn(item) { viewModel.openAttachment(mail, file) } },
                                                    onSaveAttachment = { file -> saveAttachment(item.accountId, mail, file) },
                                                    onShareAttachment = { file -> performOn(item) { viewModel.shareAttachment(mail, file) } },
                                                    loadInlineImage = { viewModel.inlineImage(mail, it, item.accountId) },
                                                    renderingDefaults = renderingPreferences.options,
                                                    unavailableFolders = owner.unavailableFolders,
                                                    contentOptionsOpen = contentOptionsOpen,
                                                    onContentOptionsOpenChange = { contentOptionsOpen = it },
                                                    onMove = { destination -> moveMail(item, movable, destination) },
                                                    onReply = { reply(item) }, onReplyAll = { replyAll(item) }, onForward = { forward(item) },
                                                    toolbarAlignment = if (twoPanes) Alignment.BottomStart else Alignment.BottomCenter,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } }
                                        } else {
                                            Surface(
                                                modifier = Modifier.fillMaxSize(), shape = RoundedCornerShape(28.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            ) {
                                                MailEmptyState(
                                                    Icons.MailW500Rounded, stringResource(Res.string.select_message),
                                                    stringResource(Res.string.select_message_hint), Modifier.fillMaxSize(),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                            }
                    }
                }
            }
        }
        if (accountSwitcherOpen) {
            AccountSwitcherSheet(
                accounts = state.accounts,
                viewId = state.viewId,
                busy = busy,
                onSelectAccount = selectAccount,
                onAddAccount = addAccount,
                onSettings = {
                    accountSwitcherOpen = false
                    onSettings()
                },
                onDismiss = { accountSwitcherOpen = false },
            )
        }
        if (choosingDestination && checked.isNotEmpty()) {
            val owner = merged.mailbox(checked.first().shown.accountId)
            CompositionLocalProvider(LocalAccountFolders provides owner.folders) {
                MoveSheet(owner.moveDestinations(folder), onMove = { choosingDestination = false; moveChecked(it) }, onDismiss = { choosingDestination = false })
            }
        }
        if (state.bulkFailures.isNotEmpty()) BulkFailureSheet(state.bulkFailures, viewModel::dismissBulkFailures)
        state.attachments?.let { (mail, files) ->
            val message = mail.copy(attachments = files)
            val owner = state.attachmentsAccountId
            AttachmentSheet(files, busy, { file -> state.download?.bytesFor(mail, file) }, failure, onDismissFailure = viewModel::dismissFailure,
                onOpen = { file -> perform { viewModel.onAccount(owner) { viewModel.openAttachment(file) } } },
                onSave = { file -> saveAttachment(owner, message, file) },
                onShare = { file -> perform { viewModel.onAccount(owner) { viewModel.shareAttachment(message, file) } } },
                onDismiss = viewModel::dismissAttachments)
        }
        // Replies stay with the receiving account, and a server draft with the account that holds it.
        val senders = if (draft.source != null || draftId != null || state.draftId != null || state.draftStatus == DraftStatus.Saving) emptyList()
            else state.accounts.filter { allAccounts && it.id != fromId }
        if (composing && ended == null) WithAccountAvatars(fromId) { Composer(
            draft, onDraft = { draft = it }, onHtmlBody = { html, text -> if (composing) draft = draft.copy(body = text, htmlBody = html) },
            from = MailSender(fromId, fromId?.let(accountNames::get) ?: account, senders, changeSender),
            error = failure?.let { stringResource(it.title) }, onDismissError = viewModel::dismissFailure,
            enabled = !busy,
            draftNotice = stringResource(when (state.draftStatus.takeIf { fromProvider.savesDrafts }) {
                null -> if (fromProvider.savesDrafts) Res.string.draft_autosave else Res.string.draft_notice
                DraftStatus.Saving -> Res.string.draft_saving
                DraftStatus.Saved -> Res.string.draft_saved
                DraftStatus.Failed -> Res.string.draft_failed
            }),
            contentNotice = if (draft.source?.kind == DraftKind.Forward) stringResource(when (fromProvider.forwardedContent) {
                ForwardedContent.InDraft -> Res.string.forward_in_draft
                ForwardedContent.OnSend -> Res.string.forward_on_send
                ForwardedContent.ByServer -> Res.string.forward_by_server
            }) else null,
            onDiscard = { viewModel.performExclusive { viewModel.onAccount(fromId) { viewModel.discardDraft() } } },
            searchContacts = { viewModel.searchContacts(it, fromId) },
            showImages = renderingPreferences.options.images,
            attachments = attachments,
            onAttach = { picked -> attachments = (attachments + picked).distinctBy { it.uri } },
            onRemoveAttachment = { attachments = attachments - it },
            onClose = {
                if (!busy) {
                    composing = false
                    // Save immediately instead of waiting for the debounce, then reload Drafts when shown.
                    if (written && fromProvider.savesDrafts) {
                        viewModel.autosave(draft, fromId)
                        perform { viewModel.onAccount(fromId) { viewModel.forgetDrafts() } }
                    }
                }
            },
            onSend = { viewModel.performExclusive { viewModel.onAccount(fromId) { viewModel.send(draft, attachments) } } },
        ) }
    }
}

val MailFailure.title: org.jetbrains.compose.resources.StringResource
    get() = when (this) {
        MailFailure.Authentication -> Res.string.error_authentication
        MailFailure.Network -> Res.string.error_network
        MailFailure.NotDownloaded -> Res.string.error_not_downloaded
        MailFailure.Throttled -> Res.string.error_throttled
        MailFailure.Rejected -> Res.string.error_rejected
        MailFailure.InvalidResponse -> Res.string.error_response
        MailFailure.SendUncertain -> Res.string.error_send_uncertain
        MailFailure.DevicePolicy -> Res.string.error_device_policy
        MailFailure.GoogleConfiguration -> Res.string.error_google_configuration
        MailFailure.NoAttachmentApp -> Res.string.error_attachment_app
        MailFailure.AttachmentTooLarge -> Res.string.error_attachment_too_large
        MailFailure.AttachmentUnreadable -> Res.string.error_attachment_unreadable
        MailFailure.ServerNotFound -> Res.string.error_server_not_found
        MailFailure.InsecureConnection -> Res.string.error_insecure_connection
    }
