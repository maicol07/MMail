package it.maicol07.mmail.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.views.mailbox.title
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Hoisted for the connect action outside the fields. Survives rotation but is never saved, because it holds the password. */
class EasFormState {
    var server by mutableStateOf("")
    var address by mutableStateOf("")
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    var discovering by mutableStateOf(false)
        private set
    var failure by mutableStateOf<MailFailure?>(null)
    var redirect by mutableStateOf<EasDiscovery.Redirect?>(null)
    val identified: Boolean get() = username.isNotBlank() && password.isNotEmpty() && isValidRecipient(address)
    val valid: Boolean get() = !discovering && identified && server.trim().startsWith("https://")

    fun credentials() = EasCredentials(server.trim(), username.trim(), password, address.trim())

    /** Only fills in the server, so the user sees where the credentials go before connecting. */
    suspend fun discover(provider: AccountMailProvider, confirmed: EasDiscovery.Redirect?) {
        discovering = true
        failure = null
        redirect = null
        try {
            when (val result = provider.discoverServer(credentials(), confirmed)) {
                is EasDiscovery.Found -> server = result.server
                is EasDiscovery.Redirect -> redirect = result
            }
        } catch (exception: MailProviderException) {
            failure = exception.failure
        } finally {
            discovering = false
        }
    }
}

@Composable
fun rememberEasFormState(): EasFormState = retain { EasFormState() }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EasCredentialsFields(form: EasFormState, provider: AccountMailProvider?, enabled: Boolean, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val editable = enabled && !form.discovering
    val redirect = form.redirect
    if (provider != null && redirect != null) AlertDialog(
        onDismissRequest = { form.redirect = null },
        title = { Text(stringResource(Res.string.eas_redirect_title)) },
        text = { Text(stringResource(Res.string.eas_redirect_message, redirect.host)) },
        confirmButton = {
            TextButton({ scope.launch { form.discover(provider, redirect) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.eas_redirect_confirm)) }
        },
        dismissButton = { TextButton({ form.redirect = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.cancel)) } },
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FormSection(Res.string.account_details) {
            OutlinedTextField(form.address, { form.address = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.email_address)) },
                singleLine = true, enabled = editable, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            OutlinedTextField(form.username, { form.username = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.eas_username)) },
                singleLine = true, enabled = editable, shape = MaterialTheme.shapes.large)
            OutlinedTextField(form.password, { form.password = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.account_password)) },
                singleLine = true, enabled = editable, shape = MaterialTheme.shapes.large, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
        FormSection(Res.string.mail_server) {
            if (provider != null) FilledTonalButton(
                onClick = { scope.launch { form.discover(provider, null) } },
                enabled = editable && form.identified, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes(),
            ) {
                if (form.discovering) LoadingIndicator(Modifier.padding(end = 8.dp).size(24.dp))
                Text(stringResource(Res.string.eas_discover))
            }
            form.failure?.let { ErrorCard(stringResource(it.title), { form.failure = null }) }
            OutlinedTextField(form.server, { form.server = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.eas_server)) },
                singleLine = true, enabled = editable, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        }
    }
}
