package it.maicol07.mmail.ui.theme

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The platform colour scheme: Material You on Android 12+, the Material baseline otherwise. */
@Composable
expect fun platformColorScheme(dark: Boolean): ColorScheme

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = platformColorScheme(dark),
        motionScheme = MotionScheme.expressive(),
    ) {
        Surface(Modifier.fillMaxSize(), content = content)
    }
}
