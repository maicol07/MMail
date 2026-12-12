package it.maicol07.mmail.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.ShieldW500Rounded
import it.maicol07.mmail.data.EasCredentials
import it.maicol07.mmail.data.isValidRecipient
import it.maicol07.mmail.resources.*
import org.jetbrains.compose.resources.stringResource

/** Hoisted so the connect action can live in a dialog button slot or in a wizard step. */
class EasFormState {
    var server by mutableStateOf("")
    var address by mutableStateOf("")
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    val valid: Boolean
        get() = server.trim().startsWith("https://") && username.isNotBlank() && password.isNotEmpty() && isValidRecipient(address)

    fun credentials() = EasCredentials(server.trim(), username.trim(), password, address.trim())
}

@Composable
fun rememberEasFormState(): EasFormState = remember { EasFormState() }

@Composable
fun EasCredentialsFields(form: EasFormState, enabled: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.ShieldW500Rounded, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(
                    stringResource(Res.string.eas_connection_notice), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        OutlinedTextField(form.server, { form.server = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.eas_server)) },
            singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large)
        OutlinedTextField(form.address, { form.address = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.email_address)) },
            singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large)
        OutlinedTextField(form.username, { form.username = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.eas_username)) },
            singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large)
        OutlinedTextField(form.password, { form.password = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.account_password)) },
            singleLine = true, enabled = enabled, shape = MaterialTheme.shapes.large, visualTransformation = PasswordVisualTransformation())
    }
}
