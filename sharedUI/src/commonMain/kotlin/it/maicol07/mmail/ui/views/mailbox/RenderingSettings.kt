package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import it.maicol07.mmail.data.RenderingOptions
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.layout.SegmentedListLayout
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedColors
import it.maicol07.mmail.ui.components.layout.expressiveSegmentedShapes
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun RenderingOptionsControls(
    options: RenderingOptions,
    onChange: (RenderingOptions) -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    SegmentedListLayout {
        RenderingSwitch(Res.string.load_images, Res.string.load_images_description, options.images, 0, 3, containerColor) { onChange(options.copy(images = it)) }
        RenderingSwitch(Res.string.allow_javascript, Res.string.allow_javascript_description, options.javaScript, 1, 3, containerColor) { onChange(options.copy(javaScript = it)) }
        RenderingSwitch(Res.string.external_styles, Res.string.external_styles_description, options.externalStyles, 2, 3, containerColor) { onChange(options.copy(externalStyles = it)) }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun RenderingSwitch(
    title: StringResource,
    description: StringResource,
    checked: Boolean,
    index: Int,
    count: Int,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { role = Role.Switch },
        shapes = ListItemDefaults.expressiveSegmentedShapes(index, count),
        colors = ListItemDefaults.expressiveSegmentedColors(containerColor = containerColor),
        supportingContent = { Text(stringResource(description)) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    ) { Text(stringResource(title)) }
}
