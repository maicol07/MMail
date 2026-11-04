package it.maicol07.mmail.ui.views.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.views.mailbox.MailboxUiState
import it.maicol07.mmail.ui.views.mailbox.title
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AddAccountDialog(registry: ProviderRegistry, state: MailboxUiState, onDismiss: () -> Unit, onSignIn: (ProviderKind, EasCredentials?) -> Unit) {
    var eas by remember { mutableStateOf(false) }
    var server by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        title = { Text(stringResource(Res.string.add_account)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (eas) {
                    Text(stringResource(Res.string.eas_connection_notice))
                    OutlinedTextField(server, { server = it }, label = { Text(stringResource(Res.string.eas_server)) }, singleLine = true, enabled = !state.busy)
                    OutlinedTextField(address, { address = it }, label = { Text(stringResource(Res.string.email_address)) }, singleLine = true, enabled = !state.busy)
                    OutlinedTextField(username, { username = it }, label = { Text(stringResource(Res.string.eas_username)) }, singleLine = true, enabled = !state.busy)
                    OutlinedTextField(password, { password = it }, label = { Text(stringResource(Res.string.account_password)) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                } else {
                    for (provider in registry.providers) {
                        val label = when (provider.kind) {
                            ProviderKind.Outlook -> Res.string.add_outlook_account
                            ProviderKind.Google -> Res.string.add_google_account
                            ProviderKind.ExchangeActiveSync -> Res.string.add_eas_account
                            ProviderKind.ImapSmtp -> continue
                        }
                        FilledTonalButton(onClick = {
                            if (provider.kind == ProviderKind.ExchangeActiveSync) eas = true else onSignIn(provider.kind, null)
                        }, enabled = provider.configured && !state.busy, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(label))
                        }
                    }
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.failure?.let { Text(stringResource(it.title), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (eas) TextButton(onClick = { onSignIn(ProviderKind.ExchangeActiveSync, EasCredentials(server.trim(), username.trim(), password, address.trim())) },
                enabled = !state.busy && server.startsWith("https://") && username.isNotBlank() && password.isNotEmpty() && isValidRecipient(address)) {
                Text(stringResource(Res.string.connect_account))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !state.busy) { Text(stringResource(Res.string.cancel)) } },
    )
}
