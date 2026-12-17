package io.silencelen.andvari.app

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silencelen.andvari.R

// Treasury/gold palette — matches the web client (aged gold on deep charcoal).
// UI-audit 2026-07 (Cut B): BOTH schemes now declare every Material3 color role the app
// renders. Before this, only the ~11 legacy base roles were themed, so M3 1.3 painted
// Cards, dialogs, the FAB, and error/tertiary surfaces from BASELINE (lavender/mauve) —
// the generic-Material look the brand exists to avoid. Every on-X/X pair below was
// contrast-computed (WCAG 2.x): text pairs ≥ 4.5:1, UI/boundary pairs ≥ 3:1. Values are
// kept in lockstep with web/src/ui/styles.css + the desktop twin by
// web/src/ui/token-lockstep.test.ts — change them THERE first.
private val Gold = Color(0xFFD0A94A)
private val GoldBright = Color(0xFFE8C66A)
private val Ink = Color(0xFFEDE4D0)
private val InkDim = Color(0xFFA79C85)
private val Bg = Color(0xFF14120E)
private val BgRaised = Color(0xFF1E1B15)
private val Edge = Color(0xFF38311F)
// a11y (Cut A parity): web dark --danger was lifted #CF6B5A → #D97F6F so danger text
// clears AA on tinted error plates; native error follows in lockstep.
private val Danger = Color(0xFFD97F6F)

private val AndvariDark = darkColorScheme(
    primary = Gold,
    onPrimary = Color(0xFF1A1509),
    primaryContainer = Color(0xFF4A3A12),
    onPrimaryContainer = Color(0xFFECD9A0),
    secondary = GoldBright,
    onSecondary = Color(0xFF1A1509),
    secondaryContainer = Edge,
    onSecondaryContainer = Ink,
    tertiary = Color(0xFF7FA86A), // the web --ok green
    onTertiary = Color(0xFF10200B),
    tertiaryContainer = Color(0xFF2A3A22),
    onTertiaryContainer = Color(0xFFC8DDB8),
    background = Bg,
    onBackground = Ink,
    surface = BgRaised,
    onSurface = Ink,
    surfaceVariant = Color(0xFF262119),
    onSurfaceVariant = InkDim,
    surfaceTint = Gold,
    inverseSurface = Ink,
    inverseOnSurface = Color(0xFF2C2517),
    inversePrimary = Color(0xFF9A7420),
    error = Danger,
    onError = Color(0xFF1A0F0B),
    errorContainer = Color(0xFF4A231C),
    onErrorContainer = Color(0xFFF2C0B5), // 8.38:1 on errorContainer — error-surface TEXT uses this
    // M3 outline borders text fields (OutlinedTextField) — must clear 3:1 vs surface
    // (was Edge #38311F ≈ 1.3:1, near-invisible). Dividers keep the old subtle tone
    // via outlineVariant (M3's Divider default).
    outline = Color(0xFF80714F),
    outlineVariant = Edge,
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF3A332A),
    surfaceDim = Bg,
    surfaceContainerLowest = Color(0xFF0F0D0A),
    surfaceContainerLow = Color(0xFF1A1712),
    surfaceContainer = BgRaised,
    surfaceContainerHigh = Color(0xFF262119),
    surfaceContainerHighest = Color(0xFF2E2820), // default filled Card / Switch track
)

private val AndvariLight = lightColorScheme(
    // Light primary #7D5E14 (web --gold-text): text in it reads 4.63:1 on a card
    // (surfaceContainerHighest), 4.98:1 in a dialog, 5.26:1 on the page; white labels 6.03:1.
    primary = Color(0xFF7D5E14),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFECDCAE),
    onPrimaryContainer = Color(0xFF3A2B05),
    secondary = Color(0xFF7D5E14),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFECE2C8),
    onSecondaryContainer = Color(0xFF2C2517),
    // The success green, also the placeholders' tone: #42672F reads 5.02:1 on a card (surfaceContainerHighest), 5.40:1
    // in a dialog, 5.70:1 on the light ground #F4EFE4, above the 4.5:1 small text needs.
    tertiary = Color(0xFF42672F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD7E6CB),
    onTertiaryContainer = Color(0xFF1C2F12),
    background = Color(0xFFF4EFE4),
    onBackground = Color(0xFF2C2517),
    surface = Color(0xFFFBF8F1),
    onSurface = Color(0xFF2C2517),
    surfaceVariant = Color(0xFFE9E1CF), // pair was silently MISSING → Material grey leaked
    onSurfaceVariant = Color(0xFF6B6047),
    surfaceTint = Color(0xFF8F6B16),
    inverseSurface = Color(0xFF2C2517),
    inverseOnSurface = Color(0xFFEDE4D0),
    inversePrimary = Gold,
    error = Color(0xFFA33A28), // 5.05:1 on a card, 5.43:1 in a dialog, 5.74:1 on the page
    onError = Color.White,
    errorContainer = Color(0xFFF6DED7),
    onErrorContainer = Color(0xFF5C1F12), // 9.85:1 — error-surface TEXT uses this
    outline = Color(0xFF857857), // 4.11:1 vs surface — text-field borders visible (was #E0D8C5 ≈ 1.3:1)
    outlineVariant = Color(0xFFE0D8C5),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFBF8F1),
    surfaceDim = Color(0xFFD8D2C2),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFBF8F1),
    surfaceContainer = Color(0xFFF4EFE4),
    surfaceContainerHigh = Color(0xFFEFE9DB),
    surfaceContainerHighest = Color(0xFFE9E1CF), // secondary #7D5E14 on this = 4.63:1 — do not darken
)

/**
 * The colours of a filled card that keeps Material's own plate: its words in the theme's full text colour. Material
 * would give a default card's words the colour it pairs with the card's plate, and in the light scheme that plate
 * equals surfaceVariant, so the words came out in the quiet onSurfaceVariant. A card that chooses its own plate does
 * not take these: it passes that plate to CardDefaults.cardColors and keeps the words Material pairs with it. These
 * are built on the filled card's colours, so an elevated or outlined card would lose its own plate here.
 */
@Composable
fun andvariCardColors(
    containerColor: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
): CardColors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor)

/**
 * The item tile's colors, the web's --glyph-hi, --glyph-lo, --edge-strong and --gold-bright: the plate's gradient from
 * [glyphHi] to [glyphLo], its border, and the letter or symbol on it. Kept in lockstep with web/src/ui/styles.css by
 * web/src/ui/token-lockstep.test.ts, like the schemes above.
 */
@Immutable
class TileColors(val glyphHi: Color, val glyphLo: Color, val edgeStrong: Color, val goldBright: Color)

internal val DarkTileColors = TileColors(
    glyphHi = Color(0xFF8A6D28),
    glyphLo = Color(0xFF2A2110),
    edgeStrong = Color(0xFF4A3F28),
    goldBright = Color(0xFFE8C66A),
)

internal val LightTileColors = TileColors(
    glyphHi = Color(0xFFE9D9A6),
    glyphLo = Color(0xFFD8BD7A),
    edgeStrong = Color(0xFFC9BFA2),
    goldBright = Color(0xFF7D5E14),
)

/** The tile colors of the theme in use; [AndvariTheme] provides the light or the dark ones with its scheme. */
val LocalTileColors = staticCompositionLocalOf { DarkTileColors }

private val serif = FontFamily.Serif
private val AndvariType = Typography(
    headlineMedium = TextStyle(fontFamily = serif, fontWeight = FontWeight.SemiBold, fontSize = 26.sp),
    titleLarge = TextStyle(fontFamily = serif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
)

// ---- brand sigils ----
// The brand (ᛅ) and empty-hoard (ᛝ) marks as GEOMETRY, not runic codepoints: the Runic
// block is absent from most default system fonts, so Text("ᛅ") renders as a tofu box on
// exactly the surfaces that lean on the mark as a trust signal (web/src/ui/Sigil.tsx
// documents the risk and ships SVG). The base color is a placeholder: render through
// [SigilMark] (or Icon), whose tint drives the actual color.

/**
 * ᛅ (long-branch ár), the brand's rune cut as a carver cuts it: two filled bands, the falling stroke first and the
 * stave over it, in a 24-unit box. The points are assets/brand/andvari-rune.svg's (web/src/ui/brand-assets.test.ts
 * compares them).
 */
val BrandSigil: ImageVector = ImageVector.Builder(
    name = "BrandSigil", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.White)) {
        moveTo(4.85f, 6.768f); lineTo(19.15f, 13.368f); lineTo(19.15f, 16.232f); lineTo(4.85f, 9.632f); close()
    }
    path(fill = SolidColor(Color.White)) {
        moveTo(10.7f, 2.35f); lineTo(13.3f, 3.55f); lineTo(13.3f, 21.25f); lineTo(10.7f, 20.05f); close()
    }
}.build()

/** ᛝ (Ingwaz), the empty-state mark, reduced to its enclosing diamond (web parity). */
val EmptySigil: ImageVector = ImageVector.Builder(
    name = "EmptySigil", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    path(
        stroke = SolidColor(Color.White), strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ) {
        moveTo(12f, 4.5f); lineTo(19f, 12f); lineToRelative(-7f, 7.5f); lineTo(5f, 12f); close() // M12 4.5 19 12l-7 7.5L5 12Z
    }
}.build()

/** One sigil render seam for every call site (app + autofill overlays): decorative
 *  (contentDescription null, the web marks are aria-hidden), tinted like the Text("ᛅ")
 *  sites it replaces. */
@Composable
fun SigilMark(vector: ImageVector, size: Dp, tint: Color = MaterialTheme.colorScheme.primary) {
    Icon(vector, contentDescription = null, tint = tint, modifier = Modifier.size(size))
}

/** The drawn name's box (res/drawable/andvari_wordmark.xml): 3017 by 980 units, 1000 to the em. */
internal const val WORDMARK_ASPECT = 3017f / 980f

/**
 * The name "andvari" as one drawing (res/drawable/andvari_wordmark.xml, assets/brand/wordmark.svg's outline), in one
 * color: the theme's text color unless a caller says otherwise. It takes the size of the text it stands in for: its
 * box is 0.98 of [fontSize]'s em, so it follows the system's font scale as that text did. A screen reader reads it as
 * "andvari".
 */
@Composable
fun Wordmark(fontSize: TextUnit, color: Color = MaterialTheme.colorScheme.onSurface) {
    val height = with(LocalDensity.current) { (fontSize * 0.98f).toDp() }
    Image(
        painterResource(R.drawable.andvari_wordmark),
        contentDescription = "andvari",
        colorFilter = ColorFilter.tint(color),
        modifier = Modifier.size(width = height * WORDMARK_ASPECT, height = height),
    )
}

// ---- appearance preference (UI-audit #26) ----

/** The three-way appearance choice. Auto = follow the system (the pre-#26 behavior). */
enum class ThemeMode(val storageValue: String) {
    Auto("auto"), Light("light"), Dark("dark");

    companion object {
        fun fromStorage(v: String?): ThemeMode = entries.firstOrNull { it.storageValue == v } ?: Auto
    }
}

/**
 * #26: device-local Auto/Light/Dark preference, persisted in the "andvari-ui"
 * SharedPreferences (where cut L put autofill_offer_dismissed — plain UI prefs, nothing
 * secret). Backed by process-wide snapshot state so EVERY [AndvariTheme] in the process —
 * the main app and the autofill overlay activities — recomposes live when Settings flips
 * it. Main-thread only (composition + the Settings tap).
 */
object ThemePref {
    private const val PREFS_NAME = "andvari-ui"
    private const val KEY = "theme_mode"

    private val state = mutableStateOf(ThemeMode.Auto)
    private var loaded = false

    /** Current mode; first call per process hydrates from disk (write-before-read, so the
     *  hydration never schedules a spurious recomposition). */
    fun mode(ctx: Context): ThemeMode {
        if (!loaded) {
            loaded = true
            state.value = ThemeMode.fromStorage(
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY, null),
            )
        }
        return state.value
    }

    fun set(ctx: Context, mode: ThemeMode) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY, mode.storageValue).apply()
        state.value = mode
    }
}

@Composable
fun AndvariTheme(content: @Composable () -> Unit) {
    // #26: the ThemePref selector gates the system signal — ONLY this selection expression
    // changed; the two schemes above stay byte-identical (token-lockstep with web/desktop).
    val dark = when (ThemePref.mode(LocalContext.current)) {
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
        ThemeMode.Auto -> isSystemInDarkTheme()
    }
    CompositionLocalProvider(LocalTileColors provides if (dark) DarkTileColors else LightTileColors) {
        MaterialTheme(
            colorScheme = if (dark) AndvariDark else AndvariLight,
            typography = AndvariType,
            content = content,
        )
    }
}
