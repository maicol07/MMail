package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.animation.*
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import it.maicol07.mmail.ui.components.expressiveFadeThrough
import it.maicol07.mmail.ui.components.expressiveSharedAxisX
import it.maicol07.mmail.ui.components.receivedLabel
import it.maicol07.mmail.ui.views.onboarding.OnboardingScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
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

private fun draftSaver(storage: ComposerStorage, accountId: String) = listSaver<Draft, String?>(
    save = { draft ->
        val html = draft.htmlBody
        val key = if (html != null && html.length > MAX_SAVED_HTML) storage.stash(accountId, html) else null
        listOf(draft.recipient, draft.subject, draft.body, draft.cc, draft.bcc, draft.source?.id, draft.source?.kind?.name, html.takeIf { key == null }, key)
    },
    restore = { values ->
        Draft(
            values[0]!!, values[1]!!, values[2]!!, values[5]?.let { DraftSource(it, DraftKind.valueOf(values[6]!!)) }, values[3]!!, values[4]!!,
            htmlBody = values[7] ?: values[8]?.let { storage.unstash(accountId, it) },
        )
    },
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MailboxScreen(
    viewModel: MailboxViewModel, renderingPreferences: RenderingPreferences, composerStorage: ComposerStorage, onSettings: () -> Unit, onAddAccount: (() -> Unit)? = null,
    /** Signs in through a chosen provider; null when no provider registry is available. */
    registry: ProviderRegistry? = null, onSignIn: ((ProviderKind, AccountCredentials?) -> Unit)? = null,
    openRequest: MessageTarget? = null, onOpenRequestHandled: () -> Unit = {},
) {
    val provider = viewModel.provider
    val state by viewModel.uiState.collectAsState()
    val mailbox = state.mailbox
    val account = state.account
    val busy = state.busy
    val failure = state.failure
    var folderId by rememberSaveable { mutableStateOf(Folder.Inbox.id) }
    val folder = Folder(folderId)
    var filter by rememberSaveable { mutableStateOf(MailFilter.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var contentOptionsOpen by rememberSaveable(selectedId) { mutableStateOf(false) }
    var composing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(stateSaver = remember(composerStorage) { draftSaver(composerStorage, state.accountId.orEmpty()) }) { mutableStateOf(Draft()) }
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
    val saveAttachment: (Mail, MailAttachment) -> Unit = { mail, file ->
        perform { viewModel.prepareAttachmentSave(mail, file); savePicker(file) }
    }
    val written = !draft.isUntouched(insertedBody)
    val composed = written || attachments.isNotEmpty()
    LaunchedEffect(state.draftId) { state.draftId?.let { draftId = it } }
    val ended = state.endedComposition?.takeIf { it.accountId == state.accountId }
    LaunchedEffect(state.accountId) { if (ended == null) draftId?.let(viewModel::restoreDraft) }
    val withContent: Draft.(Quote?) -> Draft = { quote ->
        withContent(renderingPreferences.options.htmlComposer, composerStorage.signature(state.accountId), quote = quote)
    }
    val startDraft: (Draft) -> Unit = { content ->
        viewModel.newDraft()
        draftId = null
        draft = content
        insertedBody = if (content.source?.kind == DraftKind.Forward) "" else content.body
    }
    val clearComposer: () -> Unit = {
        composing = false
        draft = Draft()
        attachments = emptyList()
        draftId = null
        insertedBody = ""
    }
    LaunchedEffect(composing, draft) {
        if (!composing || !written) return@LaunchedEffect
        delay(2_000)
        viewModel.autosave(draft)
    }
    LaunchedEffect(folder, busy) {
        if (!busy && failure == null && folder != Folder.Starred && folder !in mailbox.loadedFolders && mailbox.folders.any { it.folder == folder }) {
            perform { viewModel.loadFolder(folder) }
        }
    }
    LaunchedEffect(openRequest) {
        val target = openRequest ?: return@LaunchedEffect
        onOpenRequestHandled()
        folderId = Folder.Inbox.id
        filter = MailFilter.All
        query = ""
        perform { viewModel.openMessage(target.messageId)?.let { selectedId = it } }
    }
    // Background sync may have changed the server while the app was away; the first resume is covered by startup.
    var resumedOnce by remember { mutableStateOf(false) }
    val signedIn by rememberUpdatedState(account != null)
    LifecycleResumeEffect(Unit) {
        if (resumedOnce && signedIn) perform { viewModel.syncChanges() }
        resumedOnce = true
        onPauseOrDispose {}
    }
    val listScrollState = rememberLazyListState()
    val searchBarScrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    LaunchedEffect(folder, filter, query) {
        listScrollState.scrollToItem(0)
        searchBarScrollBehavior.state.heightOffset = 0f
        searchBarScrollBehavior.state.contentOffset = 0f
    }
    LaunchedEffect(selectedId) {
        if (selectedId == null) {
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
                registry = registry, busy = busy, failure = failure, onDismissFailure = viewModel::dismissFailure,
                configured = registry?.providers?.any { it.configured } ?: provider.configured,
                onSignIn = onSignIn, onLegacySignIn = { viewModel.performExclusive { viewModel.signIn() } },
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
        val messages = mailbox.messagesIn(folder, query, filter)
        // Once submitted, paging continues the server search instead of the folder.
        val search = mailbox.searchFor(folder, query)
        val selected = mailbox.messages.find { it.id == selectedId }
        val toggleStar: (String) -> Unit = { id ->
            perform { viewModel.toggleStar(id) }
        }
        val selectFolder: (Folder) -> Unit = {
            folderId = it.id
            filter = MailFilter.All
            selectedId = null
            scope.launch { delay(RailRippleDelay); railState.collapse() }
            perform { viewModel.loadFolder(it) }
        }
        val openSettings: () -> Unit = {
            scope.launch { delay(RailRippleDelay); railState.snapTo(WideNavigationRailValue.Collapsed); onSettings() }
        }
        val selectAccount: (String) -> Unit = { id ->
            accountSwitcherOpen = false
            perform { viewModel.selectAccount(id) }
        }
        val moveMail: (Mail, Folder) -> Unit = { mail, destination ->
            val previousFolder = mail.folder
            perform {
                viewModel.move(mail.id, destination)
                if (selectedId == mail.id) selectedId = null
                scope.launch {
                    val result = snackbar.showSnackbar(
                        when (destination) {
                            Folder.Archive -> archived
                            Folder.Trash -> trashed
                            else -> restored
                        }, actionLabel = undo,
                    )
                    if (result == SnackbarResult.ActionPerformed) perform {
                        viewModel.move(mail.id, previousFolder)
                    }
                }
            }
        }
        val swipeMail: (SwipeAction, Mail) -> Unit = { action, mail ->
            when (action) {
                SwipeAction.None -> Unit
                SwipeAction.Archive -> moveMail(mail, Folder.Archive)
                SwipeAction.Delete -> moveMail(mail, Folder.Trash)
                SwipeAction.ToggleStar -> toggleStar(mail.id)
                SwipeAction.ToggleRead -> perform {
                    viewModel.setRead(mail.id, mail.unread)
                    // An open message is marked as read again, so marking it unread closes it.
                    if (!mail.unread && selectedId == mail.id) selectedId = null
                }
            }
        }
        val reply: (Mail) -> Unit = { mail ->
            if (!composed) {
                startDraft(Draft(mail.address, mail.replySubject(), source = DraftSource(mail.id, DraftKind.Reply)).withContent(null))
            } else scope.launch { snackbar.showSnackbar(draftResumed) }
            composing = true
        }
        // Copies are not cached and the cached body may be a preview, so the message is loaded again first.
        val composeFrom: (Mail, suspend (Mail) -> Draft) -> Unit = { mail, content ->
            if (composed) {
                scope.launch { snackbar.showSnackbar(draftResumed) }
                composing = true
            } else perform {
                val prepared = content(viewModel.openMessage(mail))
                // The composer may have been opened meanwhile.
                if (!composing) {
                    startDraft(prepared)
                    composing = true
                }
            }
        }
        val replyAll: (Mail) -> Unit = { mail ->
            composeFrom(mail) { full ->
                val (to, copies) = full.replyAllRecipients(account)
                Draft(to, full.replySubject(), source = DraftSource(full.id, DraftKind.ReplyAll), cc = copies).withContent(null)
            }
        }
        val forward: (Mail) -> Unit = { mail ->
            composeFrom(mail) { full ->
                val quote = if (provider.forwardedContent == ForwardedContent.ByServer) null else {
                    val header = getString(
                        Res.string.forwarded_message, "${full.sender} <${full.address}>", receivedLabel(full.receivedAt), full.subject, full.recipient,
                    ) + "\n\n"
                    val html = withContext(Dispatchers.Default) { full.htmlBody?.let(::quotableHtml) ?: textToHtml(full.body) }
                    Quote(header + full.body, textToHtml(header) + html)
                }
                Draft(subject = full.forwardSubject(), source = DraftSource(full.id, DraftKind.Forward)).withContent(quote)
            }
        }
        val addAccount: () -> Unit = {
            accountSwitcherOpen = false
            if (onAddAccount != null) onAddAccount() else viewModel.performExclusive { viewModel.signIn() }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val permanentNavigation = maxWidth >= 1200.dp
            val twoPanes = maxWidth >= 840.dp
            PlatformBackHandler(!composing && selectedId != null && !twoPanes) { selectedId = null }
            Row(Modifier.fillMaxSize()) {
                FolderNavigationRail(
                    mailbox = mailbox,
                    selected = folder,
                    onSelect = selectFolder,
                    onSettings = openSettings,
                    railState = if (permanentNavigation) permanentRailState else railState,
                    permanent = permanentNavigation,
                    hideOnCollapse = !twoPanes,
                    account = account,
                    accountId = state.accountId,
                )
                Scaffold(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    containerColor = MaterialTheme.colorScheme.surface,
                    snackbarHost = { SnackbarHost(snackbar) },
                    floatingActionButton = {
                        if (selected == null || twoPanes) {
                            MediumExtendedFloatingActionButton(
                                onClick = { if (!composed) startDraft(Draft().withContent(null)); composing = true },
                                icon = { Icon(Icons.EditW500Rounded, null) },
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
                            if (selected == null) it.nestedScroll(searchBarScrollBehavior.nestedScrollConnection) else it
                        },
                    ) {
                        if (selected != null) {
                            MessageToolbar(
                                selected,
                                onBack = { selectedId = null },
                                onStar = { toggleStar(selected.id) }.takeUnless { selected.readOnly },
                                onContentOptions = { contentOptionsOpen = true }.takeIf { selected.htmlBody != null },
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
                                                    perform { viewModel.search(folder, it) }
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
                                        account = account,
                                        accounts = state.accounts,
                                        accountId = state.accountId,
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
                            failure?.let { error ->
                                ErrorCard(
                                    stringResource(error.title), viewModel::dismissFailure, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                            SharedTransitionLayout(Modifier.fillMaxSize().padding(end = if (twoPanes) 16.dp else 0.dp)) {
                                val motionScheme = MaterialTheme.motionScheme
                                var zIndexCounter by remember { mutableFloatStateOf(0f) }
                                val targetZIndex = remember(selectedId) { ++zIndexCounter }
                                val transition = updateTransition(selectedId, label = "Mail navigation")
                                // Mark read after opening so unread filtering does not remove the shared source mid-transition.
                                LaunchedEffect(transition.currentState, busy) {
                                    if (busy || failure != null) return@LaunchedEffect
                                    mailbox.messages.find { it.id == transition.currentState && it.id == selectedId && it.unread && !it.readOnly }?.let { mail ->
                                        perform { viewModel.setRead(mail.id, true) }
                                    }
                                }
                                val listContent: @Composable (AnimatedVisibilityScope?, Modifier) -> Unit = { visibilityScope, modifier ->
                                    MessageList(
                                        messages, folder, filter, query, if (twoPanes) selectedId else null,
                                        onOpen = { mail ->
                                            val openingFolder = folder
                                            if (folder == Folder.Drafts && provider.savesDrafts && !mail.readOnly) {
                                                if (composed) {
                                                    scope.launch { snackbar.showSnackbar(draftResumed) }
                                                    composing = true
                                                } else perform {
                                                    val resumed = viewModel.resumeDraft(mail)
                                                    draft = resumed.toDraft()
                                                    insertedBody = ""
                                                    composing = true
                                                }
                                            } else perform {
                                                val full = viewModel.openMessage(mail)
                                                if (folder == openingFolder) selectedId = full.id
                                            }
                                        },
                                        onStar = toggleStar,
                                        onAttachment = { mail -> perform { viewModel.openAttachments(mail) } },
                                        onFilter = { filter = it; selectedId = null },
                                        swipeLeft = renderingPreferences.options.swipeLeft, swipeRight = renderingPreferences.options.swipeRight,
                                        canSwipe = mailbox::canSwipe, onSwipe = swipeMail,
                                        hasMore = search?.let { it.next != null } ?: mailbox.hasMore(folder), loading = busy, loadFailed = failure != null,
                                        onRefresh = { perform { selectedId = viewModel.reload(folder, selectedId) } },
                                        onLoadMore = { perform { if (search != null) viewModel.searchMore(folder, query) else viewModel.loadMore(folder) } },
                                        scrollState = listScrollState, visibilityScope = visibilityScope, modifier = modifier,
                                    )
                                }
                                Row(Modifier.fillMaxSize()) {
                                    if (twoPanes) listContent(null, Modifier.width(380.dp).fillMaxHeight())
                                    transition.AnimatedContent(
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                        contentKey = { it },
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
                                    ) { messageId ->
                                        val mail = mailbox.messages.find { it.id == messageId }
                                        if (!twoPanes && mail == null) {
                                            listContent(this, Modifier.fillMaxSize())
                                        } else if (mail != null) {
                                            MessageDetail(
                                                mail,
                                                onAttachment = { perform { viewModel.openAttachments(mail) } },
                                                visibilityScope = if (twoPanes) null else this,
                                                busy = busy,
                                                downloadedBytes = { file -> state.download?.bytesFor(mail, file) },
                                                onOpenAttachment = { file -> perform { viewModel.openAttachment(mail, file) } },
                                                onSaveAttachment = { file -> saveAttachment(mail, file) },
                                                onShareAttachment = { file -> perform { viewModel.shareAttachment(mail, file) } },
                                                loadInlineImage = { viewModel.inlineImage(mail, it) },
                                                renderingDefaults = renderingPreferences.options,
                                                unavailableFolders = mailbox.unavailableFolders,
                                                contentOptionsOpen = contentOptionsOpen,
                                                onContentOptionsOpenChange = { contentOptionsOpen = it },
                                                onMove = { destination -> moveMail(mail, destination) },
                                                onReply = { reply(mail) }, onReplyAll = { replyAll(mail) }, onForward = { forward(mail) },
                                                toolbarAlignment = if (twoPanes) Alignment.BottomStart else Alignment.BottomCenter,
                                                modifier = Modifier.fillMaxSize(),
                                            )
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
                account = account,
                accounts = state.accounts,
                accountId = state.accountId,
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
        state.attachments?.let { (mail, files) ->
            val message = mail.copy(attachments = files)
            AttachmentSheet(files, busy, { file -> state.download?.bytesFor(mail, file) }, failure, onDismissFailure = viewModel::dismissFailure,
                onOpen = { file -> perform { viewModel.openAttachment(file) } },
                onSave = { file -> saveAttachment(message, file) },
                onShare = { file -> perform { viewModel.shareAttachment(message, file) } },
                onDismiss = viewModel::dismissAttachments)
        }
        if (composing && ended == null) Composer(
            draft, onDraft = { draft = it }, onHtmlBody = { html, text -> if (composing) draft = draft.copy(body = text, htmlBody = html) }, from = account,
            error = failure?.let { stringResource(it.title) }, onDismissError = viewModel::dismissFailure,
            enabled = !busy,
            draftNotice = stringResource(when (state.draftStatus.takeIf { provider.savesDrafts }) {
                null -> if (provider.savesDrafts) Res.string.draft_autosave else Res.string.draft_notice
                DraftStatus.Saving -> Res.string.draft_saving
                DraftStatus.Saved -> Res.string.draft_saved
                DraftStatus.Failed -> Res.string.draft_failed
            }),
            contentNotice = if (draft.source?.kind == DraftKind.Forward) stringResource(when (provider.forwardedContent) {
                ForwardedContent.InDraft -> Res.string.forward_in_draft
                ForwardedContent.OnSend -> Res.string.forward_on_send
                ForwardedContent.ByServer -> Res.string.forward_by_server
            }) else null,
            onDiscard = { viewModel.performExclusive { viewModel.discardDraft() } },
            searchContacts = viewModel::searchContacts,
            showImages = renderingPreferences.options.images,
            attachments = attachments,
            onAttach = { picked -> attachments = (attachments + picked).distinctBy { it.uri } },
            onRemoveAttachment = { attachments = attachments - it },
            onClose = {
                if (!busy) {
                    composing = false
                    // Save immediately instead of waiting for the debounce, then reload Drafts when shown.
                    if (written && provider.savesDrafts) {
                        viewModel.autosave(draft)
                        perform { viewModel.forgetDrafts() }
                    }
                }
            },
            onSend = { viewModel.performExclusive { viewModel.send(draft, attachments) } },
        )
    }
}

val MailFailure.title: org.jetbrains.compose.resources.StringResource
    get() = when (this) {
        MailFailure.Authentication -> Res.string.error_authentication
        MailFailure.Network -> Res.string.error_network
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
