package be.woeper.eclock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.math.roundToInt

/** The colours of the app. The LED display itself keeps its own colours in both themes. */
data class Pal(
    val dark: Boolean,
    val bg: Color,
    val text: Color,
    val soft: Color,
    val accent: Color,
    val good: Color,
    val bad: Color,
    val track: Color,
    val grid: Color,
    val temp: Color,
    val hum: Color,
    val dotOff: Color,
    val barNow: Color,
    val barOld: Color,
    val barNone: Color,
    val floorLine: Color,
    val baseLine: Color,
    val tickFloor: Color,
    val knob: Color,
)

val DarkPal = Pal(
    dark = true,
    bg = Color(0xFF0A1210), text = Color.White, soft = Color(0xFF9AA8A2), accent = Color(0xFFFF8A00),
    good = Color(0xFF2E9E6F), bad = Color(0xFFFF5A4A), track = Color(0xFF23342D), grid = Color(0xFF22302B),
    temp = Color(0xFFFF5A4A), hum = Color(0xFF5B8DEF), dotOff = Color(0xFF3A4742),
    barNow = Color(0xFFFFB02E), barOld = Color(0xFF47554F), barNone = Color(0xFF2B3833),
    floorLine = Color(0xFF6C7A74), baseLine = Color(0xFF3B4A44), tickFloor = Color(0xFFB8C2BD), knob = Color.White,
)

val LightPal = Pal(
    dark = false,
    bg = Color(0xFFF4F8F6), text = Color(0xFF10201A), soft = Color(0xFF5B6B65), accent = Color(0xFFD96A00),
    good = Color(0xFF1E8A5C), bad = Color(0xFFD6402E), track = Color(0xFFD5E0DB), grid = Color(0xFFDCE5E1),
    temp = Color(0xFFD6402E), hum = Color(0xFF3F6FD1), dotOff = Color(0xFFB7C4BE),
    barNow = Color(0xFFE89A00), barOld = Color(0xFF8FA19A), barNone = Color(0xFFD0DAD5),
    floorLine = Color(0xFF7F8F89), baseLine = Color(0xFFB0BDB7), tickFloor = Color(0xFF7A8A84), knob = Color(0xFF10201A),
)

val LocalPal = staticCompositionLocalOf { DarkPal }

val pal: Pal
    @Composable @ReadOnlyComposable get() = LocalPal.current

/** "%.1f" etc. with a dot, like the clock and the iOS app (not the phone's number format). */
fun String.us(vararg args: Any?): String = String.format(Locale.US, this, *args)

/** "#rrggbb" as the devices store it. */
fun parseHex(hex: String): Color {
    val h = hex.trim().trim('#', ' ')
    val v = if (h.length == 6) h.toIntOrNull(16) else null
    return Color(0xFF000000.toInt() or ((v ?: 0xFFFFFF) and 0xFFFFFF))
}

fun Color.toHex(): String {
    fun c(x: Float) = (x.coerceIn(0f, 1f) * 255f).roundToInt()
    return "#%02x%02x%02x".us(c(red), c(green), c(blue))
}
