package it.maicol07.mmail.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Shape
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.AttachFileW500Rounded

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MailAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick, modifier = modifier.size(48.dp),
            shapes = IconButtonDefaults.shapes(),
        ) { Icon(icon, contentDescription = label) }
    }
}

@Composable
fun AttachmentChip(filename: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector = Icons.AttachFileW500Rounded) {
    AssistChip(
        onClick = onClick,
        label = { Text(filename, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(icon, null, modifier = Modifier.size(18.dp)) },
        shape = CircleShape,
        modifier = modifier.heightIn(min = 48.dp),
    )
}

@Composable
fun SenderAvatar(
    name: String, index: Int, modifier: Modifier = Modifier, address: String = "", owner: Boolean = false,
    shape: Shape = CircleShape, size: Dp = 44.dp,
) {
    val loader = LocalAvatarLoader.current
    val options = LocalAvatarOptions.current
    val image by key(loader, address, owner, options) {
        produceState<ImageBitmap?>(null) { value = loader?.load(address, owner, options) }
    }
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (index % 3) {
        0 -> colors.primaryContainer to colors.onPrimaryContainer
        1 -> colors.tertiaryContainer to colors.onTertiaryContainer
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    val loaded = image
    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = if (loaded == null) background else Color.Transparent,
        contentColor = foreground,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (loaded == null) {
                // Hidden, or screen readers spell the initial before the name.
                Text(name.take(1).uppercase(), Modifier.semantics { hideFromAccessibility() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            } else {
                Image(loaded, null, Modifier.matchParentSize(), contentScale = ContentScale.Fit)
            }
        }
    }
}

/** Formats the server timestamp at display time so zone and locale changes apply. */
fun receivedLabel(receivedAt: Long?): String = receivedAt?.let {
    Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
}.orEmpty()
