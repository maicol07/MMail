package it.maicol07.mmail.ui.views.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.MailW500Rounded
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.*
import it.maicol07.mmail.ui.views.mailbox.MailboxUiState
import it.maicol07.mmail.ui.views.mailbox.title
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AddAccountDialog(registry: ProviderRegistry, state: MailboxUiState, onDismiss: () -> Unit, onDismissFailure: () -> Unit, onSignIn: (ProviderKind, AccountCredentials?) -> Unit) {
    /** The provider whose server details are being entered. */
    var editing by remember { mutableStateOf<ProviderKind?>(null) }
    val form = rememberEasFormState()
    val imapForm = rememberImapFormState()
    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        icon = { Icon(Icons.MailW500Rounded, null) },
        title = { Text(stringResource(editing?.label ?: Res.string.add_account)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val motionScheme = MaterialTheme.motionScheme
                val layoutDirection = LocalLayoutDirection.current
                AnimatedContent(
                    editing,
                    transitionSpec = { expressiveStepTransition(motionScheme, layoutDirection, forward = targetState != null) },
                ) { kind ->
                    if (kind == ProviderKind.ExchangeActiveSync) EasCredentialsFields(form, registry.provider(ProviderKind.ExchangeActiveSync), enabled = !state.busy)
                    else if (kind == ProviderKind.Imap) ImapCredentialsFields(imapForm, enabled = !state.busy)
                    else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(Res.string.choose_provider_description), style = MaterialTheme.typography.bodyMedium)
                        ProviderPicker(registry, enabled = !state.busy) { picked ->
                            if (picked == ProviderKind.ExchangeActiveSync || picked == ProviderKind.Imap) editing = picked else onSignIn(picked, null)
                        }
                    }
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failure?.let { ErrorCard(stringResource(it.title), onDismissFailure) }
            }
        },
        confirmButton = {
            val kind = editing
            if (kind != null) TextButton(
                onClick = { onSignIn(kind, if (kind == ProviderKind.Imap) imapForm.credentials() else form.credentials()) },
                enabled = !state.busy && if (kind == ProviderKind.Imap) imapForm.credentials().isValid else form.valid, shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(Res.string.connect_account)) }
        },
        dismissButton = {
            TextButton(onClick = { if (editing != null) editing = null else onDismiss() }, enabled = !state.busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (editing != null) Res.string.navigate_back else Res.string.cancel))
            }
        },
    )
}
