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
fun AddAccountDialog(registry: ProviderRegistry, state: MailboxUiState, onDismiss: () -> Unit, onDismissFailure: () -> Unit, onSignIn: (ProviderKind, EasCredentials?) -> Unit) {
    var eas by remember { mutableStateOf(false) }
    val form = rememberEasFormState()
    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        icon = { Icon(Icons.MailW500Rounded, null) },
        title = { Text(stringResource(if (eas) Res.string.provider_eas else Res.string.add_account)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val motionScheme = MaterialTheme.motionScheme
                val layoutDirection = LocalLayoutDirection.current
                AnimatedContent(
                    eas,
                    transitionSpec = { expressiveStepTransition(motionScheme, layoutDirection, forward = targetState) },
                ) { showEas ->
                    if (showEas) EasCredentialsFields(form, registry.provider(ProviderKind.ExchangeActiveSync), enabled = !state.busy)
                    else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(Res.string.choose_provider_description), style = MaterialTheme.typography.bodyMedium)
                        ProviderPicker(registry, enabled = !state.busy) { kind ->
                            if (kind == ProviderKind.ExchangeActiveSync) eas = true else onSignIn(kind, null)
                        }
                    }
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failure?.let { ErrorCard(stringResource(it.title), onDismissFailure) }
            }
        },
        confirmButton = {
            if (eas) TextButton(
                onClick = { onSignIn(ProviderKind.ExchangeActiveSync, form.credentials()) },
                enabled = !state.busy && form.valid, shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(Res.string.connect_account)) }
        },
        dismissButton = {
            TextButton(onClick = { if (eas) eas = false else onDismiss() }, enabled = !state.busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (eas) Res.string.navigate_back else Res.string.cancel))
            }
        },
    )
}
