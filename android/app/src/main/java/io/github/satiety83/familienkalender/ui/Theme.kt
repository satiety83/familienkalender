package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.LocalTime

private val lightColors = lightColorScheme(
    primary = Color(0xFF3557A6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FA),
    onPrimaryContainer = Color(0xFF0F2350),
    secondary = Color(0xFF5B6478),
    background = Color(0xFFF7F8FC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEDEFF5),
    onSurfaceVariant = Color(0xFF4A5060),
    error = Color(0xFFC62828),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFFAFC4FF),
    onPrimary = Color(0xFF102A66),
    primaryContainer = Color(0xFF2B4280),
    onPrimaryContainer = Color(0xFFDCE4FA),
    secondary = Color(0xFFBCC5DA),
    onSecondary = Color(0xFF262F40),
    secondaryContainer = Color(0xFF38435A),
    onSecondaryContainer = Color(0xFFDCE4FA),
    background = Color(0xFF11141B),
    onBackground = Color(0xFFE4E6EE),
    surface = Color(0xFF1A1E27),
    onSurface = Color(0xFFE4E6EE),
    surfaceVariant = Color(0xFF272C38),
    onSurfaceVariant = Color(0xFFB9BFCE),
    surfaceContainerLowest = Color(0xFF0D1016),
    surfaceContainerLow = Color(0xFF1A1E27),
    surfaceContainer = Color(0xFF1E232D),
    surfaceContainerHigh = Color(0xFF232935),
    surfaceContainerHighest = Color(0xFF272C38),
    outline = Color(0xFF7F8798),
    outlineVariant = Color(0xFF3D4454),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF5F1412),
)

/** Wann die App dunkel ist. */
enum class DarkMode(val label: String) {
    SYSTEM("Wie das Gerät"),
    LIGHT("Hell"),
    DARK("Dunkel"),
    EVENING("Abends dunkel"),
}

private val EVENING_FROM: LocalTime = LocalTime.of(19, 0)
private val EVENING_TO: LocalTime = LocalTime.of(7, 0)

private fun isEvening(t: LocalTime = LocalTime.now()) = t >= EVENING_FROM || t < EVENING_TO

/** Hell oder dunkel fest vorgegeben; null = wie das Gerät. */
internal fun DarkMode.fixedDark(): Boolean? = when (this) {
    DarkMode.SYSTEM -> null
    DarkMode.LIGHT -> false
    DarkMode.DARK -> true
    DarkMode.EVENING -> isEvening()
}

/** Wann „Abends dunkel“ das nächste Mal umschaltet. */
internal fun DarkMode.nextDarkSwitch(now: LocalDateTime): LocalDateTime? =
    if (this != DarkMode.EVENING) null
    else listOf(EVENING_TO, EVENING_FROM).map { now.toLocalDate().atTime(it) }.firstOrNull { it > now }
        ?: now.toLocalDate().plusDays(1).atTime(EVENING_TO)

@Composable
fun isDark(mode: DarkMode): Boolean {
    val system = isSystemInDarkTheme()
    val evening by produceState(isEvening()) {
        while (true) {
            value = isEvening()
            delay((60 - LocalTime.now().second).coerceAtLeast(1) * 1000L)
        }
    }
    return when (mode) {
        DarkMode.SYSTEM -> system
        DarkMode.LIGHT -> false
        DarkMode.DARK -> true
        DarkMode.EVENING -> evening
    }
}

private val LocalDark = staticCompositionLocalOf { false }

/** Personenfarbe als Schriftfarbe: im dunklen Modus aufgehellt, damit sie lesbar bleibt. */
@Composable
fun Color.asText(): Color = if (LocalDark.current) lerp(this, Color.White, 0.45f) else this

@Composable
fun FamilyTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDark provides dark) {
        MaterialTheme(colorScheme = if (dark) darkColors else lightColors, content = content)
    }
}
