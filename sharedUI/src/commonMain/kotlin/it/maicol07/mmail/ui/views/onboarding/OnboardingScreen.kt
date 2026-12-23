package it.maicol07.mmail.ui.views.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.*
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.views.mailbox.title
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedColors
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Signed-out welcome. [onAddAccount] is null when no provider registry is available; the single sign-in of [onLegacySignIn] is used instead. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OnboardingScreen(
    busy: Boolean,
    failure: MailFailure?,
    onDismissFailure: () -> Unit,
    configured: Boolean,
    onAddAccount: (() -> Unit)?,
    onLegacySignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AppMark()
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(Res.string.onboarding_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(Res.string.onboarding_subtitle),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            OnboardingFeatures()
            Spacer(Modifier.height(24.dp))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 16.dp))
            failure?.let { ErrorCard(stringResource(it.title), onDismissFailure, Modifier.padding(bottom = 16.dp)) }
            if (!configured && onAddAccount == null) {
                Text(
                    stringResource(Res.string.outlook_configuration_required), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 16.dp),
                )
            }
            Button(
                onClick = onAddAccount ?: onLegacySignIn,
                enabled = configured && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(if (onAddAccount == null) Res.string.sign_in_outlook else Res.string.onboarding_get_started))
                Spacer(Modifier.width(8.dp))
                Icon(Icons.ArrowForwardW500Rounded, null)
            }
        }
    }
}

/** The app mark: the launcher's scalloped shape. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppMark() {
    Surface(Modifier.size(120.dp), shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primaryContainer) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.MailW500Rounded, null, Modifier.size(56.dp)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OnboardingFeatures() {
    val features = listOf(
        Triple(Icons.PersonW500Rounded, Res.string.onboarding_feature_accounts, Res.string.onboarding_feature_accounts_description),
        Triple(Icons.InboxW500Rounded, Res.string.onboarding_feature_offline, Res.string.onboarding_feature_offline_description),
        Triple(Icons.ShieldW500Rounded, Res.string.onboarding_feature_privacy, Res.string.onboarding_feature_privacy_description),
    )
    SegmentedListLayout {
        features.forEachIndexed { index, (icon, title: StringResource, description: StringResource) ->
            ListItem(
                leadingContent = {
                    Surface(shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Icon(icon, null, Modifier.padding(10.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                },
                supportingContent = { Text(stringResource(description)) },
                shapes = ListItemDefaults.expressiveSegmentedShapes(index, features.size),
                colors = ListItemDefaults.expressiveSegmentedColors(),
            ) { Text(stringResource(title)) }
        }
    }
}
