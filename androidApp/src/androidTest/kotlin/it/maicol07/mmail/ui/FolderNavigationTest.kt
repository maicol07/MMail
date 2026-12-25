package it.maicol07.mmail.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import it.maicol07.mmail.data.AccountFolder
import it.maicol07.mmail.data.Folder
import it.maicol07.mmail.data.MailboxState
import it.maicol07.mmail.ui.theme.AppTheme
import it.maicol07.mmail.ui.views.mailbox.FolderNavigationRail
import it.maicol07.mmail.ui.views.mailbox.LocalAccountFolders
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3ExpressiveApi::class)
class FolderNavigationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun permanentRailCollapsesToIconsAndOpensOtherFolders() {
        val folders = listOf(AccountFolder(Folder("projects"), "Projects"))
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("en"))) {
                AppTheme(dark = false) {
                    CompositionLocalProvider(LocalAccountFolders provides folders) { Box(Modifier.requiredSize(400.dp, 800.dp)) {
                        FolderNavigationRail(
                            mailbox = MailboxState(folders = folders),
                            selected = Folder.Inbox, onSelect = {}, onSettings = {},
                            railState = rememberWideNavigationRailState(WideNavigationRailValue.Expanded),
                            permanent = true, hideOnCollapse = true, account = "a@example.com",
                        )
                    } }
                }
            }
        }
        compose.onNodeWithText("a@example.com").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close folders").performClick()
        compose.onNodeWithText("a@example.com").assertDoesNotExist()
        compose.onNodeWithText("Other folders").performClick()
        compose.onNodeWithContentDescription("Close folders").assertIsDisplayed()
        compose.onNodeWithText("Projects").assertExists()
    }
}
