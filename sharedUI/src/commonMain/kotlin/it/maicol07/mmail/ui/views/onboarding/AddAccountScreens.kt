package it.maicol07.mmail.ui.views.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.*
import it.maicol07.mmail.ui.views.mailbox.MailboxUiState
import it.maicol07.mmail.ui.views.mailbox.title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** First step of adding an account, also after onboarding. Microsoft and Google sign in from here, the others need server details. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChooseProviderScreen(registry: ProviderRegistry, state: MailboxUiState, onBack: () -> Unit, onDismissFailure: () -> Unit, onPick: (ProviderKind) -> Unit) {
    AddAccountScaffold(
        title = Res.string.choose_provider,
        subtitle = Res.string.choose_provider_description.takeIf { state.accounts.isEmpty() },
        state = state, onBack = onBack, onDismissFailure = onDismissFailure,
    ) {
        Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
            if (state.busy) ContainedLoadingIndicator(Modifier.size(120.dp)) else AppMark()
        }
        ProviderPicker(registry, enabled = !state.busy, onPick = onPick)
    }
}

@Composable
fun EasAccountScreen(provider: AccountMailProvider?, state: MailboxUiState, onBack: () -> Unit, onDismissFailure: () -> Unit, onConnect: (AccountCredentials) -> Unit) {
    val form = rememberEasFormState()
    ServerDetailsScreen(
        ProviderKind.ExchangeActiveSync, Res.string.eas_connection_notice, state, valid = form.valid, onBack, onDismissFailure,
        onConnect = { onConnect(form.credentials()) },
    ) { EasCredentialsFields(form, provider, enabled = !state.busy) }
}

@Composable
fun ImapAccountScreen(state: MailboxUiState, onBack: () -> Unit, onDismissFailure: () -> Unit, onConnect: (AccountCredentials) -> Unit) {
    val form = rememberImapFormState()
    ServerDetailsScreen(
        ProviderKind.Imap, Res.string.imap_connection_notice, state, valid = form.credentials().isValid, onBack, onDismissFailure,
        onConnect = { onConnect(form.credentials()) },
    ) { ImapCredentialsFields(form, enabled = !state.busy) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ServerDetailsScreen(
    kind: ProviderKind,
    notice: StringResource,
    state: MailboxUiState,
    valid: Boolean,
    onBack: () -> Unit,
    onDismissFailure: () -> Unit,
    onConnect: () -> Unit,
    fields: @Composable () -> Unit,
) {
    AddAccountScaffold(
        title = kind.label, subtitle = kind.description, state = state, onBack = onBack, onDismissFailure = onDismissFailure,
        bottomBar = {
            Box(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val height = ButtonDefaults.MediumContainerHeight
                Button(
                    onClick = onConnect, enabled = valid && !state.busy, shapes = ButtonDefaults.shapesFor(height),
                    contentPadding = ButtonDefaults.contentPaddingFor(height), modifier = Modifier.widthIn(max = ContentWidth).fillMaxWidth().heightIn(min = height),
                ) {
                    Text(stringResource(Res.string.connect_account), style = ButtonDefaults.textStyleFor(height))
                    Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
                    if (state.busy) LoadingIndicator(Modifier.size(ButtonDefaults.iconSizeFor(height)))
                    else Icon(Icons.ArrowForwardW500Rounded, null, Modifier.size(ButtonDefaults.iconSizeFor(height)))
                }
            }
        },
    ) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(Modifier.size(72.dp), shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.secondary) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.ShieldW500Rounded, null, Modifier.size(32.dp)) }
                }
                Text(stringResource(notice), style = MaterialTheme.typography.bodyMedium)
            }
        }
        fields()
    }
}

private val ContentWidth = 560.dp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddAccountScaffold(
    title: StringResource,
    subtitle: StringResource?,
    state: MailboxUiState,
    onBack: () -> Unit,
    onDismissFailure: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val pane = stringResource(title)
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).semantics { paneTitle = pane },
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(pane, Modifier.semantics { heading() }) },
                subtitle = subtitle?.let { { Text(stringResource(it)) } },
                navigationIcon = { MailAction(Icons.ArrowBackW500Rounded, stringResource(Res.string.navigate_back), onBack) },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = ContentWidth).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // Above the fields, so a failed sign-in is not left below the visible part of a long form.
                state.failure?.let { ErrorCard(stringResource(it.title), onDismissFailure) }
                content()
            }
        }
    }
}
