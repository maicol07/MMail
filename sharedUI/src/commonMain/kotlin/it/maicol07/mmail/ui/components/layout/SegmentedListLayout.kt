package it.maicol07.mmail.ui.components.layout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SegmentedListLayout(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap), content = content)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ListItemDefaults.expressiveSegmentedShapes(index: Int, count: Int): ListItemShapes =
    // Material's single-item default is square; keep lone groups rounded too.
    if (count == 1) shapes(shape = MaterialTheme.shapes.large) else segmentedShapes(index, count)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ListItemDefaults.expressiveSegmentedColors(
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    selectedContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    selectedContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    selectedLeadingContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    selectedTrailingContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
): ListItemColors = segmentedColors(
    containerColor = containerColor,
    selectedContainerColor = selectedContainerColor,
    selectedContentColor = selectedContentColor,
    selectedLeadingContentColor = selectedLeadingContentColor,
    selectedTrailingContentColor = selectedTrailingContentColor,
)
