package it.maicol07.mmail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.CloseW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.ErrorW500Rounded
import it.maicol07.mmail.resources.Res
import it.maicol07.mmail.resources.close
import org.jetbrains.compose.resources.stringResource

/** Inline failure message on the error container, with an optional action placed under the text and a close button. */
@Composable
fun ErrorCard(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.ErrorW500Rounded, contentDescription = null, modifier = Modifier.padding(top = 12.dp).size(24.dp))
            Column(Modifier.weight(1f).align(Alignment.CenterVertically).padding(vertical = 12.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                action?.invoke()
            }
            MailAction(Icons.CloseW500Rounded, stringResource(Res.string.close), onDismiss)
        }
    }
}
