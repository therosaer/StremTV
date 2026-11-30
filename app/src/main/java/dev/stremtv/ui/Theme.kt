package dev.stremtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

val Ink = Color(0xFF0B0B0D)

// Neutral ramp, text roles and hairline used across every screen.
val Raised = Color(0xFF1C1C1F)
val TextPrimary = Color.White
val TextSecondary = Color.White.copy(alpha = .72f)
val TextMuted = Color.White.copy(alpha = .5f)
val Hairline = Color.White.copy(alpha = .10f)
val PanelScrim = Color(0xEB0B0B0D)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun StremTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Ink,
            surface = Raised,
            onSurface = Color.White,
            onBackground = Color.White,
            primary = Color.White,
            onPrimary = Color.Black,
        ),
    ) {
        // Phone-style Material3 widgets (text fields) need their own dark scheme, and TV Text needs a white default.
        androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(background = Ink, surface = Ink)) {
            androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides Color.White) {
                Box(Modifier.fillMaxSize().background(Ink)) { content() }
            }
        }
    }
}
