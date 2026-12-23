package it.maicol07.mmail.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** One server's host, port and encryption; [ports] are the standard ones for each kind of encryption. */
class MailServerFormState(private val ports: Map<MailSecurity, Int>) {
    var host by mutableStateOf("")
    var port by mutableStateOf(ports.getValue(MailSecurity.Tls).toString())
    var security by mutableStateOf(MailSecurity.Tls)
        private set

    /** Follows the encryption's standard port unless the user typed another one. */
    fun select(value: MailSecurity) {
        if (port.toIntOrNull() == ports[security]) port = ports.getValue(value).toString()
        security = value
    }

    fun server() = MailServer(host.trim(), port.trim().toIntOrNull() ?: 0, security)
}

/** Hoisted for the connect action outside the fields. Survives rotation but is never saved, because it holds the password. */
class ImapFormState {
    var address by mutableStateOf("")
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    val imap = MailServerFormState(mapOf(MailSecurity.Tls to 993, MailSecurity.StartTls to 143))
    val smtp = MailServerFormState(mapOf(MailSecurity.Tls to 465, MailSecurity.StartTls to 587))

    fun credentials() = ImapCredentials(address.trim(), username.trim(), password, imap.server(), smtp.server())
}

@Composable
fun rememberImapFormState(): ImapFormState = retain { ImapFormState() }

@Composable
fun ImapCredentialsFields(form: ImapFormState, enabled: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FormSection(Res.string.account_details) {
            OutlinedTextField(form.address, { form.address = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.email_address)) },
                singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            OutlinedTextField(form.username, { form.username = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.eas_username)) },
                singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large)
            OutlinedTextField(form.password, { form.password = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.account_password)) },
                singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        }
        FormSection(Res.string.incoming_mail) { MailServerFields(form.imap, Res.string.imap_server, Res.string.imap_port, Res.string.imap_security, enabled) }
        FormSection(Res.string.outgoing_mail) { MailServerFields(form.smtp, Res.string.smtp_server, Res.string.smtp_port, Res.string.smtp_security, enabled) }
    }
}

@Composable
private fun MailServerFields(form: MailServerFormState, host: StringResource, port: StringResource, security: StringResource, enabled: Boolean) {
    OutlinedTextField(form.host, { form.host = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(host)) },
        singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    val description = stringResource(security)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = description }) {
        MailSecurity.entries.forEachIndexed { index, value ->
            SegmentedButton(
                selected = form.security == value, onClick = { form.select(value) }, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index, MailSecurity.entries.size),
            ) { Text(when (value) { MailSecurity.Tls -> "SSL/TLS"; MailSecurity.StartTls -> "STARTTLS" }) }
        }
    }
    OutlinedTextField(form.port, { form.port = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(port)) },
        singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

/** A titled group of fields on its own container. */
@Composable
internal fun FormSection(title: StringResource, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }.padding(start = 8.dp),
        )
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}
