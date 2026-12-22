package it.maicol07.mmail.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.mentionQuery
import it.maicol07.mmail.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Formats offered by the toolbar, named after the browser editing commands that toggle them. */
enum class TextFormat(val command: String, val icon: ImageVector, val label: StringResource) {
    Bold("bold", Icons.FormatBoldW500Rounded, Res.string.format_bold),
    Italic("italic", Icons.FormatItalicW500Rounded, Res.string.format_italic),
    Underline("underline", Icons.FormatUnderlinedW500Rounded, Res.string.format_underline),
    BulletedList("insertUnorderedList", Icons.FormatListBulletedW500Rounded, Res.string.format_bulleted_list),
    NumberedList("insertOrderedList", Icons.FormatListNumberedW500Rounded, Res.string.format_numbered_list),
}

/** Selection state and commands of an [HtmlEditor]. */
@Stable
class HtmlEditorState {
    var formats: Set<TextFormat> by mutableStateOf(emptySet())
        private set
    /** The contact name being typed after an @, if any. */
    var mention: String? by mutableStateOf(null)
        private set
    internal var execute: (function: String, argument: String) -> Unit = { _, _ -> }

    internal fun select(textBefore: String, commands: List<String>) {
        formats = TextFormat.entries.filter { it.command in commands }.toSet()
        mention = mentionQuery(textBefore, textBefore.length)
    }

    fun toggle(format: TextFormat) = execute("format", format.command)
    fun clearFormatting() = execute("format", "removeFormat")
    fun link(url: String) = execute("link", url)
    fun completeMention(name: String) = execute("mention", name)
}

/** Edits HTML in place, keeping content such as tables that has no toolbar control. [html] is only read when the editor opens. */
@Composable
expect fun HtmlEditor(
    html: String, onChange: (html: String, text: String) -> Unit, state: HtmlEditorState,
    placeholder: String, images: Boolean, enabled: Boolean, onFocus: () -> Unit, modifier: Modifier,
)

/** Adds the scheme a typed address usually omits; null when [value] is not a web or email link. */
internal fun linkUrl(value: String): String? {
    val text = value.trim()
    val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(?!\\d)").find(text)?.groupValues?.get(1)?.lowercase()
    return when {
        text.isEmpty() || text.any { it.isWhitespace() } -> null
        scheme in setOf("http", "https", "mailto", "tel") -> text
        scheme != null -> null
        '@' in text && '/' !in text -> "mailto:$text"
        else -> "https://$text"
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun HtmlEditorToolbar(state: HtmlEditorState, enabled: Boolean, modifier: Modifier = Modifier) {
    var linking by remember { mutableStateOf(false) }
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
        TextFormat.entries.forEach { format ->
            IconToggleButton(format in state.formats, { state.toggle(format) }, Modifier.size(48.dp), enabled = enabled) {
                Icon(format.icon, stringResource(format.label))
            }
        }
        IconButton({ linking = true }, Modifier.size(48.dp), enabled = enabled) {
            Icon(Icons.LinkW500Rounded, stringResource(Res.string.insert_link))
        }
        IconButton(state::clearFormatting, Modifier.size(48.dp), enabled = enabled) {
            Icon(Icons.FormatClearW500Rounded, stringResource(Res.string.clear_formatting))
        }
    }
    if (linking) {
        var address by remember { mutableStateOf("") }
        val url = linkUrl(address)
        AlertDialog(
            onDismissRequest = { linking = false },
            title = { Text(stringResource(Res.string.insert_link)) },
            text = {
                OutlinedTextField(
                    address, { address = it }, label = { Text(stringResource(Res.string.link_address)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            },
            confirmButton = {
                TextButton({ url?.let(state::link); linking = false }, enabled = url != null) { Text(stringResource(Res.string.insert)) }
            },
            dismissButton = { TextButton({ linking = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}
