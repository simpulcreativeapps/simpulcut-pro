package io.github.artcraftandroid.capcraft.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Official 3-Theme Studio Design System from Simpul Creative Apps (`d:\SimpulCreativeApps\styles.css`):
 * 1. Light (Warm Ivory & Cyan • Default)
 * 2. Dark (OLED Midnight Obsidian)
 * 3. Expressive (Editorial Lavender & Violet)
 *
 * Note: [LIQUID_GLASS] is retained only as a hidden legacy enum entry for backwards source compatibility
 * and is automatically migrated to [DARK] in [loadSavedStudioTheme].
 */
enum class SimpulStudioTheme(
    val label: String,
    val subtitle: String,
    val isDark: Boolean,
    val previewBg: Color,
    val previewAccent: Color,
    val isSelectable: Boolean = true,
) {
    LIGHT(
        label = "Light",
        subtitle = "Warm Ivory & Cyan • Default",
        isDark = false,
        previewBg = Color(0xFFFFFFFF),
        previewAccent = Color(0xFF00CAE0),
    ),
    DARK(
        label = "Dark",
        subtitle = "OLED Midnight Obsidian",
        isDark = true,
        previewBg = Color(0xFF070914),
        previewAccent = Color(0xFF38BDF8),
    ),
    EXPRESSIVE(
        label = "Expressive",
        subtitle = "Editorial Lavender & Violet",
        isDark = false,
        previewBg = Color(0xFFECEEFF),
        previewAccent = Color(0xFF4F46E5),
    ),
    LIQUID_GLASS(
        label = "Liquid Glass",
        subtitle = "Translucent Deep Sapphire",
        isDark = true,
        previewBg = Color(0xFF081542),
        previewAccent = Color(0xFF38BDF8),
        isSelectable = false,
    ),
    ;

    companion object {
        /** The 3 official user-selectable studio themes (`Light`, `Dark`, `Expressive`). */
        val selectableEntries: List<SimpulStudioTheme> = listOf(LIGHT, DARK, EXPRESSIVE)
    }
}

private const val SIMPUL_PREFS = "simpulcut_prefs"
private const val KEY_STUDIO_THEME = "studio_theme"
private const val KEY_PREVIEW_SCALE = "preview_scale"

/**
 * Selectable preview resolution scale for the Editor (B1 optimization for mid/low-end ARM64 phones).
 * Export always renders at 100% full target resolution regardless of preview scale.
 */
enum class PreviewScale(
    val label: String,
    val badge: String,
    val subtitle: String,
    val divisor: Int,
) {
    AUTO(
        label = "Auto (Smart)",
        badge = "Auto",
        subtitle = "1/2 playback • 1/4 with effects • 1/1 paused",
        divisor = 0,
    ),
    FULL(
        label = "Full (1/1)",
        badge = "1/1",
        subtitle = "Full 1080p preview (high GPU load)",
        divisor = 1,
    ),
    HALF(
        label = "Half (1/2)",
        badge = "1/2",
        subtitle = "4× fewer pixels • Fast & sharp",
        divisor = 2,
    ),
    QUARTER(
        label = "Quarter (1/4)",
        badge = "1/4",
        subtitle = "16× fewer pixels • Smooth with effects",
        divisor = 4,
    ),
    EIGHTH(
        label = "Eighth (1/8)",
        badge = "1/8",
        subtitle = "64× fewer pixels • Max FPS on budget phones",
        divisor = 8,
    ),
}

/** Reactive global state for the active Simpul Creative Apps theme. */
val ActiveStudioThemeState = mutableStateOf(SimpulStudioTheme.LIGHT)

/** Reactive global state for the Editor preview resolution scale. */
val ActivePreviewScaleState = mutableStateOf(PreviewScale.AUTO)

fun loadSavedStudioTheme(context: Context): SimpulStudioTheme {
    val prefs = context.getSharedPreferences(SIMPUL_PREFS, Context.MODE_PRIVATE)
    val saved = prefs.getString(KEY_STUDIO_THEME, SimpulStudioTheme.LIGHT.name)
    val rawTheme = SimpulStudioTheme.entries.firstOrNull { it.name == saved } ?: SimpulStudioTheme.LIGHT
    // Automatically migrate any legacy saved LIQUID_GLASS preference to DARK
    val theme = if (rawTheme == SimpulStudioTheme.LIQUID_GLASS || !rawTheme.isSelectable) {
        SimpulStudioTheme.DARK.also {
            prefs.edit().putString(KEY_STUDIO_THEME, it.name).apply()
        }
    } else {
        rawTheme
    }
    ActiveStudioThemeState.value = theme
    val savedScale = prefs.getString(KEY_PREVIEW_SCALE, PreviewScale.AUTO.name)
    ActivePreviewScaleState.value = PreviewScale.entries.firstOrNull { it.name == savedScale } ?: PreviewScale.AUTO
    return theme
}

fun saveStudioTheme(context: Context, theme: SimpulStudioTheme) {
    ActiveStudioThemeState.value = theme
    context.getSharedPreferences(SIMPUL_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_STUDIO_THEME, theme.name)
        .apply()
}

fun savePreviewScale(context: Context, scale: PreviewScale) {
    ActivePreviewScaleState.value = scale
    context.getSharedPreferences(SIMPUL_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_PREVIEW_SCALE, scale.name)
        .apply()
}

/** SimpulCut Pro's editor palette: dark NLE chrome with cyan accent. */
object Palette {
    val Black = Color(0xFF000000)
    /** The editor's chrome: top bar, timeline and dock. */
    val Chrome = Color(0xFF0D0D0D)
    /** Panels and sheets over the editor. */
    val Panel = Color(0xFF1A1A1A)
    /** Cards and raised rows. */
    val Card = Color(0xFF242424)
    val CardPressed = Color(0xFF2E2E2E)
    val Divider = Color(0xFF2A2A2A)
    val Accent = Color(0xFF00CAE0)
    /** Words on the accent: the Export button's dark ink. */
    val OnAccent = Color(0xFF1E2129)
    /** The editor's top part: top bar, preview surround and play bar. */
    val EditorTop = Color(0xFF141414)
    /** The timeline and the bottom bar under it. */
    val Timeline = Color(0xFF1C1C1C)
    /** The bottom bar while a clip is selected, and the panels. */
    val DockSelected = Color(0xFF262626)
    /** The back button of a bottom bar level. */
    val DockBack = Color(0xFF3C3C3C)
    /** Labels and icons in the bottom bar. */
    val DockText = Color(0xFFD4D4D4)
    /** The resolution chip in the top bar. */
    val Chip = Color(0xFF292A2C)
    /** The "add audio" / "add text" rows and their tiles. */
    val HintRow = Color(0xFF262626)
    val HintIcon = Color(0xFF6B6B70)
    val Text = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFA3A3A3)
    val TextTertiary = Color(0xFF6B6B6B)
    val Disabled = Color(0xFF4D4D4D)
    /** Timeline clip colours by row. */
    val TextClip = Color(0xFFE67300)
    /** Captions, a lighter amber than titles. */
    val CaptionClip = Color(0xFFDA9208)
    val EffectClip = Color(0xFF7E61EE)
    val FilterClip = Color(0xFFE36BBF)
    val StickerClip = Color(0xFFDCB108)
    val AudioClip = Color(0xFF2A5256)
    /** Beat marks on sound clips. */
    val Beat = Color(0xFFFFD60A)
    val AudioWave = Color(0xFF00B2C2)
    val OverlayClip = Color(0xFF2B2B2B)
    val Danger = Color(0xFFFF4D4F)
}

object Type {
    val Title = TextStyle(color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    val Body = TextStyle(color = Palette.Text, fontSize = 14.sp)
    val BodyStrong = TextStyle(color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    val Small = TextStyle(color = Palette.TextSecondary, fontSize = 12.sp)
    val Tiny = TextStyle(color = Palette.TextSecondary, fontSize = 10.sp)
    val DockLabel = TextStyle(color = Palette.Text, fontSize = 10.sp)
}

@Composable
fun CapCraftTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        loadSavedStudioTheme(context)
    }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.OnAccent,
            background = Palette.Black,
            surface = Palette.Panel,
            onSurface = Palette.Text,
            onBackground = Palette.Text,
        ),
        content = content,
    )
}
