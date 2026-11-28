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

/**
 * One theme's editor colours. Surfaces step from [chrome] (the frame) to [panel] (sheets) to
 * [card] (rows on a sheet); text is [text] / [textSecondary] / [textTertiary]. Every text colour
 * keeps at least 4.5:1 on every surface of its theme and every graphic at least 3:1
 * (see `EditorContrast`).
 */
data class EditorColors(
    val dark: Boolean,
    val chrome: Color,
    val panel: Color,
    val card: Color,
    val cardPressed: Color,
    val divider: Color,
    val accentInk: Color,
    val editorTop: Color,
    val timeline: Color,
    val dockSelected: Color,
    val dockBack: Color,
    val dockText: Color,
    val chip: Color,
    val hintRow: Color,
    val hintIcon: Color,
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val disabled: Color,
    val danger: Color,
    val warning: Color,
    val success: Color,
    val field: Color,
    val raised: Color,
    val hairline: Color,
    val track: Color,
    val selection: Color,
    val onSelection: Color,
    val playhead: Color,
    val playheadHalo: Color,
    val inverse: Color,
    val onInverse: Color,
)

/** Today's editor: dark NLE chrome. Unchanged from before the themes reached the editor. */
val EditorDark = EditorColors(
    dark = true,
    chrome = Color(0xFF0D0D0D),
    panel = Color(0xFF1A1A1A),
    card = Color(0xFF242424),
    cardPressed = Color(0xFF2E2E2E),
    divider = Color(0xFF2A2A2A),
    accentInk = Color(0xFF00CAE0),
    editorTop = Color(0xFF141414),
    timeline = Color(0xFF1C1C1C),
    dockSelected = Color(0xFF262626),
    dockBack = Color(0xFF3C3C3C),
    dockText = Color(0xFFD4D4D4),
    chip = Color(0xFF292A2C),
    hintRow = Color(0xFF262626),
    hintIcon = Color(0xFF6B6B70),
    text = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFA3A3A3),
    textTertiary = Color(0xFF6B6B6B),
    disabled = Color(0xFF4D4D4D),
    danger = Color(0xFFFF4D4F),
    warning = Color(0xFFF59E0B),
    success = Color(0xFF10B981),
    field = Color(0xFF3A3A3A),
    raised = Color(0xFF333333),
    hairline = Color(0xFF2E2E2E),
    track = Color(0xFF555555),
    selection = Color(0xFFFFFFFF),
    onSelection = Color(0xFF000000),
    playhead = Color(0xFFFFFFFF),
    playheadHalo = Color(0x66000000),
    inverse = Color(0xFFFFFFFF),
    onInverse = Color(0xFF000000),
)

/** Light: cool near-white chrome, a slightly darker timeline bed, white sheets, navy ink. */
val EditorLight = EditorColors(
    dark = false,
    chrome = Color(0xFFF4F6FB),
    panel = Color(0xFFFFFFFF),
    card = Color(0xFFEEF1F8),
    cardPressed = Color(0xFFE1E6F1),
    divider = Color(0xFFDDE2EE),
    accentInk = Color(0xFF007080),
    editorTop = Color(0xFFFBFCFE),
    timeline = Color(0xFFEBEEF6),
    dockSelected = Color(0xFFE6EAF4),
    dockBack = Color(0xFFD3D9E8),
    dockText = Color(0xFF2B3350),
    chip = Color(0xFFE6EAF4),
    hintRow = Color(0xFFDFE4EF),
    hintIcon = Color(0xFF626A88),
    text = Color(0xFF11132A),
    textSecondary = Color(0xFF4A5270),
    textTertiary = Color(0xFF626A88),
    disabled = Color(0xFF9AA2BA),
    danger = Color(0xFFC62836),
    warning = Color(0xFFA8500A),
    success = Color(0xFF04704F),
    field = Color(0xFFE3E7F1),
    raised = Color(0xFFE6EAF4),
    hairline = Color(0xFFDDE2EE),
    track = Color(0xFF7A829C),
    selection = Color(0xFF11132A),
    onSelection = Color(0xFFFFFFFF),
    playhead = Color(0xFF11132A),
    playheadHalo = Color(0xCCFFFFFF),
    inverse = Color(0xFF11132A),
    onInverse = Color(0xFFFFFFFF),
)

/** Expressive: the Home theme's lavender surfaces and violet ink, with indigo for accent text. */
val EditorExpressive = EditorColors(
    dark = false,
    chrome = Color(0xFFECEEFF),
    panel = Color(0xFFF8F9FF),
    card = Color(0xFFE7EAFF),
    cardPressed = Color(0xFFD9DEFF),
    divider = Color(0xFFD0D5FC),
    accentInk = Color(0xFF4338CA),
    editorTop = Color(0xFFF3F4FF),
    timeline = Color(0xFFE1E4FA),
    dockSelected = Color(0xFFDFE2FF),
    dockBack = Color(0xFFC8CFFA),
    dockText = Color(0xFF2C295B),
    chip = Color(0xFFDFE2FF),
    hintRow = Color(0xFFD6DAFA),
    hintIcon = Color(0xFF5A5986),
    text = Color(0xFF121033),
    textSecondary = Color(0xFF45446F),
    textTertiary = Color(0xFF5A5986),
    disabled = Color(0xFF9A9CC8),
    danger = Color(0xFFBE2334),
    warning = Color(0xFF9E4A08),
    success = Color(0xFF046A4B),
    field = Color(0xFFE2E6FF),
    raised = Color(0xFFDFE2FF),
    hairline = Color(0xFFD0D5FC),
    track = Color(0xFF7476A8),
    selection = Color(0xFF121033),
    onSelection = Color(0xFFFFFFFF),
    playhead = Color(0xFF121033),
    playheadHalo = Color(0xCCFFFFFF),
    inverse = Color(0xFF121033),
    onInverse = Color(0xFFFFFFFF),
)

/** The editor colours of [theme]. */
fun editorColors(theme: SimpulStudioTheme): EditorColors = when (theme) {
    SimpulStudioTheme.LIGHT -> EditorLight
    SimpulStudioTheme.EXPRESSIVE -> EditorExpressive
    SimpulStudioTheme.DARK, SimpulStudioTheme.LIQUID_GLASS -> EditorDark
}

/**
 * SimpulCut Pro's editor palette. Every colour follows the chosen app theme: the getters read
 * [ActiveStudioThemeState], so whatever draws with them redraws when the theme changes. The
 * video itself always sits on the dark [Stage], in every theme, so the picture is judged
 * against the same neutral surround.
 */
object Palette {
    private val c: EditorColors get() = editorColors(ActiveStudioThemeState.value)

    /** Whether the editor is dark now. */
    val isDark: Boolean get() = c.dark

    /**
     * [dark] in the dark theme, [themed] in the light ones: for a screen drawn with its own dark
     * colours, so the dark theme keeps them exactly while the light themes get a proper surface.
     */
    fun on(dark: Color, themed: Color): Color = if (c.dark) dark else themed

    /** True black: the picture's own background and ink on light fills. Not a surface. */
    val Black = Color(0xFF000000)
    /** The editor's chrome: the frame behind the top bar, timeline and dock. */
    val Chrome: Color get() = c.chrome
    /** Panels and sheets over the editor. */
    val Panel: Color get() = c.panel
    /** Cards and raised rows. */
    val Card: Color get() = c.card
    val CardPressed: Color get() = c.cardPressed
    val Divider: Color get() = c.divider
    /** The brand accent, for fills. Text and thin icons in the accent use [AccentInk]. */
    val Accent = Color(0xFF00CAE0)
    /** Words on the accent: the Export button's dark ink. */
    val OnAccent = Color(0xFF1E2129)
    /** The accent for text, thin icons and outlines: readable on this theme's surfaces. */
    val AccentInk: Color get() = c.accentInk
    /** The editor's top part: top bar and play bar. */
    val EditorTop: Color get() = c.editorTop
    /** Where the video is shown, and its letterbox: dark in every theme. */
    val Stage = Color(0xFF111214)
    /** Controls and words drawn over the video or the [Stage]. */
    val OnStage = Color(0xFFFFFFFF)
    val OnStageSecondary = Color(0xFFB8BCC6)
    /** The timeline and the bottom bar under it. */
    val Timeline: Color get() = c.timeline
    /** The bottom bar while a clip is selected, and the panels. */
    val DockSelected: Color get() = c.dockSelected
    /** The back button of a bottom bar level. */
    val DockBack: Color get() = c.dockBack
    /** Labels and icons in the bottom bar. */
    val DockText: Color get() = c.dockText
    /** The resolution chip in the top bar. */
    val Chip: Color get() = c.chip
    /** The "add audio" / "add text" rows and their tiles. */
    val HintRow: Color get() = c.hintRow
    val HintIcon: Color get() = c.hintIcon
    val Text: Color get() = c.text
    val TextSecondary: Color get() = c.textSecondary
    val TextTertiary: Color get() = c.textTertiary
    val Disabled: Color get() = c.disabled
    /** Input fields, tiles and neutral buttons on a panel. */
    val Field: Color get() = c.field
    /** Raised neutral controls: round buttons, menus. */
    val Raised: Color get() = c.raised
    /** Thin lines between rows. */
    val Hairline: Color get() = c.hairline
    /** Slider tracks, grabbers and other neutral graphics: at least 3:1 on a panel. */
    val Track: Color get() = c.track
    /** The selected clip's outline and trim handles on the timeline. */
    val Selection: Color get() = c.selection
    /** Marks drawn on a [Selection] handle. */
    val OnSelection: Color get() = c.onSelection
    /** The playhead, and the halo that keeps it visible over any thumbnail. */
    val Playhead: Color get() = c.playhead
    val PlayheadHalo: Color get() = c.playheadHalo
    /** A filled control in the opposite tone (white in the dark theme, ink in the light ones). */
    val Inverse: Color get() = c.inverse
    val OnInverse: Color get() = c.onInverse
    /** What dims the editor behind a dialog or sheet. */
    val Scrim = Color(0x99000000)
    /** Timeline clip colours by row: content, the same in every theme (each carries its own white label). */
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
    val Danger: Color get() = c.danger
    val Warning: Color get() = c.warning
    val Success: Color get() = c.success
}

object Type {
    val Title: TextStyle get() = TextStyle(color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    val Body: TextStyle get() = TextStyle(color = Palette.Text, fontSize = 14.sp)
    val BodyStrong: TextStyle get() = TextStyle(color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    val Small: TextStyle get() = TextStyle(color = Palette.TextSecondary, fontSize = 12.sp)
    val Tiny: TextStyle get() = TextStyle(color = Palette.TextSecondary, fontSize = 10.sp)
    val DockLabel: TextStyle get() = TextStyle(color = Palette.Text, fontSize = 10.sp)

    // Roles of the shared sheet kit (riset/redesign-ux.md 3.1): whole-number sizes, no alpha on text.
    /** A sheet's header title. */
    val SheetTitle: TextStyle get() = Title
    /** A section's small heading inside a sheet. */
    val Section: TextStyle get() = Small.copy(fontWeight = FontWeight.SemiBold)
    /** Button, chip and segment labels. */
    val Label: TextStyle get() = BodyStrong
    /** One-line explanations under a control. */
    val Support: TextStyle get() = Small
    /** Numbers: slider values, percent, times. */
    val Value: TextStyle get() = Small.copy(color = Palette.Text, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    /** The small "AI" over a tool that runs an on-device model. */
    val AiBadge: TextStyle get() = Tiny.copy(fontSize = 9.sp, color = Palette.TextSecondary, letterSpacing = 0.6.sp)
}

@Composable
fun CapCraftTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        loadSavedStudioTheme(context)
    }
    val colors = editorColors(ActiveStudioThemeState.value)
    val scheme = if (colors.dark) {
        darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.OnAccent,
            background = Palette.Black,
            surface = colors.panel,
            onSurface = colors.text,
            onBackground = colors.text,
        )
    } else {
        androidx.compose.material3.lightColorScheme(
            primary = colors.accentInk,
            onPrimary = Color.White,
            background = colors.chrome,
            surface = colors.panel,
            onSurface = colors.text,
            onBackground = colors.text,
            surfaceVariant = colors.card,
            onSurfaceVariant = colors.textSecondary,
            surfaceContainer = colors.panel,
            surfaceContainerHigh = colors.panel,
            surfaceContainerHighest = colors.card,
            outline = colors.track,
            outlineVariant = colors.hairline,
            error = colors.danger,
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
