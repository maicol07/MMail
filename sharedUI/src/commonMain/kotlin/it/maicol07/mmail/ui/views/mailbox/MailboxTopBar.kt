package it.maicol07.mmail.ui.views.mailbox

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.Icons
import io.github.kingsword09.symbolcraft.symbols.icons.materialsymbols.icons.*
import it.maicol07.mmail.data.Folder
import it.maicol07.mmail.data.MailAccount
import it.maicol07.mmail.resources.*
import it.maicol07.mmail.ui.components.MailAction
import org.jetbrains.compose.resources.stringResource

/**
 * AppBarWithSearch disables the soft keyboard unless paired with an expanded search view;
 * TopAppBar keeps enterAlways scroll behavior while letting the in-place field open the keyboard.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MailboxTopBar(
    folder: Folder,
    query: String, onQueryChange: (String) -> Unit, onSearch: (String) -> Unit,
    onMenu: (() -> Unit)?,
    account: String, accounts: List<MailAccount>, viewId: String?, shownViews: ShownViews, busy: Boolean,
    onAccounts: () -> Unit, onQuickSwitch: (String) -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val hideKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    TopAppBar(
        expandedHeight = 72.dp,
        scrollBehavior = scrollBehavior,
        windowInsets = WindowInsets(0),
        navigationIcon = {
            if (onMenu != null) MailAction(Icons.MenuW500Rounded, stringResource(Res.string.menu), { hideKeyboard(); onMenu() })
        },
        title = {
            ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                Surface(
                    shape = SearchBarDefaults.inputFieldShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                ) {
                    SearchBarDefaults.InputField(
                        query = query, onQueryChange = onQueryChange,
                        onSearch = { hideKeyboard(); onSearch(it) },
                        // The list filters in place, so the field never expands into a search view.
                        expanded = false, onExpandedChange = {},
                        placeholder = {
                            Text(
                                stringResource(Res.string.search_in_folder, folderTitle(folder)),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = { Icon(Icons.SearchW500Rounded, null) },
                        trailingIcon = if (query.isNotEmpty()) ({
                            MailAction(Icons.CloseW500Rounded, stringResource(Res.string.clear_search), { onQueryChange("") })
                        }) else null,
                    )
                }
            }
        },
        actions = {
            AccountSwitcherButton(
                account = account, accounts = accounts, viewId = viewId, shownViews = shownViews, busy = busy,
                onClick = { hideKeyboard(); onAccounts() },
                onQuickSwitch = onQuickSwitch,
                modifier = Modifier.padding(end = 4.dp),
            )
        },
    )
}
