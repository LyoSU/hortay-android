package dev.lyo.hortay.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * The hue of one Settings category's icon tile on the Profile page: each category gets its own
 * colour so the column of tiles is scannable, yet all of them read as one soft family.
 *
 * A hue is a fixed seed (OKLCH hue angle + the chroma of its icon colour), not a theme colour:
 * the theme has no rose or teal role. To keep the seeds from clashing with a wallpaper-derived
 * scheme, every seed is **harmonised toward the current `primary`** ([harmonizedHue]) — rotated
 * a fifth of the way along the shortest arc, at most [MAX_HARMONIZE_DEGREES] — the same idea as
 * material-color-utilities' `Blend.harmonize`, done in OKLCH so lightness stays put. The seeds
 * below are chosen so that against the brand indigo primary they land on the approved mockup's
 * colours; under dynamic colour the whole family leans toward the wallpaper's hue.
 *
 * Tones are fixed per mode (light: a pale container, a deep icon; dark: a deep container, a pale
 * icon), so every tile clears 4.5:1 between icon and container whatever the hue — covered by
 * `SettingsHueTest`.
 */
@Immutable
internal enum class SettingsHue(val seedHueDegrees: Float, val chroma: Float) {
    Rose(seedHueDegrees = 11f, chroma = 0.115f),
    Amber(seedHueDegrees = 93f, chroma = 0.085f),
    Indigo(seedHueDegrees = 280f, chroma = 0.13f),
    Teal(seedHueDegrees = 174f, chroma = 0.06f),
    Green(seedHueDegrees = 123f, chroma = 0.08f),
    Orange(seedHueDegrees = 58f, chroma = 0.095f),
    Blue(seedHueDegrees = 250f, chroma = 0.095f),
    Violet(seedHueDegrees = 304f, chroma = 0.12f),

    /** Near-neutral grey-blue, for rows that are not a setting of their own (About). */
    Slate(seedHueDegrees = 270f, chroma = 0.03f),
}

/** Container and icon colour of one [SettingsIconTile]. */
@Immutable
internal data class SettingsTileColors(val container: Color, val content: Color)

/** [settingsTileColors] for the theme in effect; recomputed only when primary or the mode changes. */
@Composable
internal fun SettingsHue.tileColors(): SettingsTileColors {
    val primary = MaterialTheme.colorScheme.primary
    val dark = LocalHortayDarkTheme.current
    return remember(this, primary, dark) { settingsTileColors(this, primary, dark) }
}

internal fun settingsTileColors(hue: SettingsHue, primary: Color, dark: Boolean): SettingsTileColors {
    val h = harmonizedHue(hue.seedHueDegrees, primary)
    return if (dark) {
        SettingsTileColors(
            container = oklch(DARK_CONTAINER_L, hue.chroma * DARK_CONTAINER_CHROMA, h),
            content = oklch(DARK_CONTENT_L, hue.chroma * DARK_CONTENT_CHROMA, h),
        )
    } else {
        SettingsTileColors(
            container = oklch(LIGHT_CONTAINER_L, hue.chroma * LIGHT_CONTAINER_CHROMA, h),
            content = oklch(LIGHT_CONTENT_L, hue.chroma, h),
        )
    }
}

/**
 * [seedDegrees] rotated toward [primary]'s OKLCH hue by [HARMONIZE_FRACTION] of the shortest
 * arc, capped at [MAX_HARMONIZE_DEGREES]. A near-grey primary (monochrome dynamic schemes) has
 * no meaningful hue, so the seed is kept as is.
 */
internal fun harmonizedHue(seedDegrees: Float, primary: Color): Float {
    val (_, a, b) = toOklab(primary)
    if (hypot(a, b) < MIN_PRIMARY_CHROMA) return seedDegrees
    val primaryHue = Math.toDegrees(atan2(b, a).toDouble()).toFloat()
    val diff = shortestArc(seedDegrees, primaryHue)
    val rotation = (diff * HARMONIZE_FRACTION).coerceIn(-MAX_HARMONIZE_DEGREES, MAX_HARMONIZE_DEGREES)
    return normalizeDegrees(seedDegrees + rotation)
}

/** Signed shortest rotation (−180..180] that takes [from] to [to]. */
internal fun shortestArc(from: Float, to: Float): Float {
    val d = normalizeDegrees(to - from)
    return if (d > 180f) d - 360f else d
}

private fun normalizeDegrees(d: Float): Float = ((d % 360f) + 360f) % 360f

/** OKLCH → sRGB, clamped into gamut (these chromas are low, so clamping barely moves a channel). */
internal fun oklch(l: Float, c: Float, hueDegrees: Float): Color {
    val rad = Math.toRadians(hueDegrees.toDouble())
    val a = (c * cos(rad)).toFloat()
    val b = (c * sin(rad)).toFloat()
    val l1 = l + 0.3963377774f * a + 0.2158037573f * b
    val m1 = l - 0.1055613458f * a - 0.0638541728f * b
    val s1 = l - 0.0894841775f * a - 1.2914855480f * b
    val lc = l1 * l1 * l1
    val mc = m1 * m1 * m1
    val sc = s1 * s1 * s1
    val r = 4.0767416621f * lc - 3.3077115913f * mc + 0.2309699292f * sc
    val g = -1.2684380046f * lc + 2.6097574011f * mc - 0.3413193965f * sc
    val bl = -0.0041960863f * lc - 0.7034186147f * mc + 1.7076147010f * sc
    return Color(red = encode(r), green = encode(g), blue = encode(bl))
}

/** sRGB → OKLab (L, a, b). */
internal fun toOklab(color: Color): Triple<Float, Float, Float> {
    val r = decode(color.red)
    val g = decode(color.green)
    val b = decode(color.blue)
    val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
    val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
    val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
    return Triple(
        0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s,
        1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s,
        0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s,
    )
}

/** WCAG relative luminance, for the contrast test. */
internal fun relativeLuminance(color: Color): Float =
    0.2126f * decode(color.red) + 0.7152f * decode(color.green) + 0.0722f * decode(color.blue)

private fun decode(c: Float): Float =
    if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()

private fun encode(linear: Float): Float {
    val x = linear.coerceIn(0f, 1f)
    val v = if (x <= 0.0031308f) 12.92f * x else 1.055f * x.toDouble().pow(1 / 2.4).toFloat() - 0.055f
    return v.coerceIn(0f, 1f)
}

/** Share of the arc between a seed and primary that harmonising rotates the seed by. */
private const val HARMONIZE_FRACTION = 0.2f

/** Upper bound of that rotation, so a far-away seed keeps its own identity. */
internal const val MAX_HARMONIZE_DEGREES = 15f

/** Below this OKLab chroma the primary is treated as grey (no hue to lean toward). */
private const val MIN_PRIMARY_CHROMA = 0.02f

private const val LIGHT_CONTAINER_L = 0.93f
private const val LIGHT_CONTAINER_CHROMA = 0.24f
private const val LIGHT_CONTENT_L = 0.45f
private const val DARK_CONTAINER_L = 0.31f
private const val DARK_CONTAINER_CHROMA = 0.35f
private const val DARK_CONTENT_L = 0.84f
private const val DARK_CONTENT_CHROMA = 0.6f
