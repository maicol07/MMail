package it.maicol07.mmail.ui.views.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.PlatformBackHandler
import it.maicol07.mmail.data.*
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.*
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.views.mailbox.title
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class OnboardingStep { Welcome, Provider, Eas, Imap }

private val OnboardingStepSaver = Saver<OnboardingStep, Int>({ it.ordinal }, { OnboardingStep.entries[it] })

/**
 * Signed-out wizard: what the app does, which provider to use, and the server details when Exchange ActiveSync or IMAP is picked.
 * [onSignIn] is null when no provider registry is available; the single sign-in of [onLegacySignIn] is used instead.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OnboardingScreen(
    registry: ProviderRegistry?,
    busy: Boolean,
    failure: MailFailure?,
    onDismissFailure: () -> Unit,
    configured: Boolean,
    onSignIn: ((ProviderKind, AccountCredentials?) -> Unit)?,
    onLegacySignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var step by rememberSaveable(stateSaver = OnboardingStepSaver) { mutableStateOf(OnboardingStep.Welcome) }
    val form = rememberEasFormState()
    val imapForm = rememberImapFormState()
    val previousStep = if (step == OnboardingStep.Eas || step == OnboardingStep.Imap) OnboardingStep.Provider else OnboardingStep.Welcome
    PlatformBackHandler(step != OnboardingStep.Welcome && !busy) { step = previousStep }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            OnboardingHero(step)
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(if (step == OnboardingStep.Welcome) Res.string.onboarding_title else Res.string.choose_provider),
                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (step == OnboardingStep.Welcome) Res.string.onboarding_subtitle else Res.string.choose_provider_description),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            val motionScheme = MaterialTheme.motionScheme
            val layoutDirection = LocalLayoutDirection.current
            AnimatedContent(
                step, Modifier.fillMaxWidth(),
                transitionSpec = {
                    expressiveStepTransition(motionScheme, layoutDirection, forward = targetState.ordinal > initialState.ordinal)
                },
            ) { current ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (current) {
                        OnboardingStep.Welcome -> OnboardingFeatures()
                        OnboardingStep.Provider -> if (registry != null && onSignIn != null) {
                            ProviderPicker(registry, enabled = !busy) { kind ->
                                when (kind) {
                                    ProviderKind.ExchangeActiveSync -> step = OnboardingStep.Eas
                                    ProviderKind.Imap -> step = OnboardingStep.Imap
                                    ProviderKind.Outlook, ProviderKind.Google -> onSignIn(kind, null)
                                }
                            }
                        }
                        OnboardingStep.Eas -> EasCredentialsFields(form, registry?.provider(ProviderKind.ExchangeActiveSync), enabled = !busy)
                        OnboardingStep.Imap -> ImapCredentialsFields(imapForm, enabled = !busy)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 16.dp))
            failure?.let { ErrorCard(stringResource(it.title), onDismissFailure, Modifier.padding(bottom = 16.dp)) }
            if (!configured && onSignIn == null) {
                Text(
                    stringResource(Res.string.outlook_configuration_required), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 16.dp),
                )
            }
            when (step) {
                OnboardingStep.Welcome -> Button(
                    onClick = { if (onSignIn == null) onLegacySignIn() else step = OnboardingStep.Provider },
                    enabled = configured && !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(if (onSignIn == null) Res.string.sign_in_outlook else Res.string.onboarding_get_started))
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.ArrowForwardW500Rounded, null)
                }
                OnboardingStep.Provider -> Unit
                OnboardingStep.Eas -> Button(
                    onClick = { onSignIn?.invoke(ProviderKind.ExchangeActiveSync, form.credentials()) },
                    enabled = !busy && form.valid, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.connect_account)) }
                OnboardingStep.Imap -> Button(
                    onClick = { onSignIn?.invoke(ProviderKind.Imap, imapForm.credentials()) },
                    enabled = !busy && imapForm.credentials().isValid, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.connect_account)) }
            }
            if (step != OnboardingStep.Welcome) {
                TextButton(
                    onClick = { step = previousStep },
                    enabled = !busy, shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.navigate_back)) }
            }
        }
    }
}

/** The app mark: the launcher's scalloped shape, turning as the wizard advances. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OnboardingHero(step: OnboardingStep) {
    val rotation by animateFloatAsState(step.ordinal * 20f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "Onboarding mark")
    Surface(
        Modifier.size(120.dp).graphicsLayer { rotationZ = rotation },
        shape = MaterialShapes.Cookie9Sided.toShape(), color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                Icons.MailW500Rounded, null, Modifier.size(56.dp).graphicsLayer { rotationZ = -rotation },
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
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
                colors = ListItemDefaults.segmentedColors(),
            ) { Text(stringResource(title)) }
        }
    }
}
