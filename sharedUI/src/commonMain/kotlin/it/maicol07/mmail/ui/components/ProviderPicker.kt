package it.maicol07.mmail.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.ChevronRightW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.DnsW500Rounded
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.MailW500Rounded
import it.maicol07.mmail.data.ProviderKind
import it.maicol07.mmail.data.ProviderRegistry
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedColors
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

val ProviderKind.label: StringResource
    get() = when (this) {
        ProviderKind.Outlook -> Res.string.provider_outlook
        ProviderKind.Google -> Res.string.provider_google
        ProviderKind.ExchangeActiveSync -> Res.string.provider_eas
        ProviderKind.Imap -> Res.string.provider_imap
    }

val ProviderKind.description: StringResource
    get() = when (this) {
        ProviderKind.Outlook -> Res.string.provider_outlook_description
        ProviderKind.Google -> Res.string.provider_google_description
        ProviderKind.ExchangeActiveSync -> Res.string.provider_eas_description
        ProviderKind.Imap -> Res.string.provider_imap_description
    }

/** Brand mark of [kind] on a neutral container, so provider colours stay untinted by the theme. */
@Composable
fun ProviderIcon(kind: ProviderKind, modifier: Modifier = Modifier) {
    Surface(modifier, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        when (kind) {
            ProviderKind.Outlook -> Image(painterResource(Res.drawable.provider_microsoft), null, Modifier.padding(8.dp).size(24.dp))
            ProviderKind.Google -> Image(painterResource(Res.drawable.provider_google), null, Modifier.padding(8.dp).size(24.dp))
            ProviderKind.ExchangeActiveSync ->
                Icon(Icons.DnsW500Rounded, null, Modifier.padding(8.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            ProviderKind.Imap ->
                Icon(Icons.MailW500Rounded, null, Modifier.padding(8.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Segmented provider list of the add-account flow. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProviderPicker(registry: ProviderRegistry, enabled: Boolean, modifier: Modifier = Modifier, onPick: (ProviderKind) -> Unit) {
    SegmentedListLayout(modifier) {
        registry.providers.forEachIndexed { index, provider ->
            ListItem(
                onClick = { onPick(provider.kind) },
                enabled = provider.configured && enabled,
                leadingContent = { ProviderIcon(provider.kind) },
                supportingContent = {
                    Text(stringResource(if (provider.configured) provider.kind.description else Res.string.provider_not_configured))
                },
                trailingContent = { Icon(Icons.ChevronRightW500Rounded, null) },
                shapes = ListItemDefaults.expressiveSegmentedShapes(index, registry.providers.size),
                colors = ListItemDefaults.expressiveSegmentedColors(),
            ) { Text(stringResource(provider.kind.label)) }
        }
    }
}
