package gh.codespace.ssh.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val CodespaceColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = ObsidianBg,
    primaryContainer = ElectricCyanContainer,
    onPrimaryContainer = TextPrimary,
    secondary = EmeraldMint,
    onSecondary = ObsidianBg,
    secondaryContainer = EmeraldContainer,
    onSecondaryContainer = TextPrimary,
    tertiary = AmberGlow,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    outline = ObsidianOutline,
    error = CoralError,
    errorContainer = CoralContainer,
    onErrorContainer = TextPrimary
)

@Composable
fun CodespaceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CodespaceColorScheme,
        typography = CodespaceTypography,
        content = content
    )
}
