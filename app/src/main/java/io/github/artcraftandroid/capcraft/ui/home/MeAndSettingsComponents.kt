package io.github.artcraftandroid.capcraft.ui.home

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.SolidColor
import io.github.artcraftandroid.capcraft.R
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestCategory
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestFramework
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestPayload
import io.github.artcraftandroid.capcraft.engine.feedback.FeatureRequestStatus
import kotlinx.coroutines.launch
import io.github.artcraftandroid.capcraft.engine.update.UpdateChannel
import io.github.artcraftandroid.capcraft.engine.update.UpdateCheckInterval
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.PreviewScale
import io.github.artcraftandroid.capcraft.ui.SimpulStudioTheme

/**
 * Application UI language preference (`Settings → Preferences → Language`).
 * - [ENGLISH]: Active default 100% consumer-friendly English interface.
 * - Future entries are explicitly labeled `isAvailable = false` ("Coming Soon") per AGENTS.md §2.
 */
enum class AppLanguage(
    val code: String,
    val displayName: String,
    val subtitle: String,
    val isAvailable: Boolean,
) {
    ENGLISH(
        code = "en",
        displayName = "English",
        subtitle = "Default application language • Active",
        isAvailable = true,
    ),
    INDONESIAN(
        code = "id",
        displayName = "Bahasa Indonesia",
        subtitle = "Full Indonesian UI localization",
        isAvailable = false,
    ),
}

private const val SIMPUL_LANG_PREFS = "simpulcut_prefs"
private const val KEY_APP_LANGUAGE = "app_language"

val ActiveAppLanguageState = mutableStateOf(AppLanguage.ENGLISH)

fun loadSavedAppLanguage(context: Context): AppLanguage {
    val prefs = context.getSharedPreferences(SIMPUL_LANG_PREFS, Context.MODE_PRIVATE)
    val saved = prefs.getString(KEY_APP_LANGUAGE, AppLanguage.ENGLISH.code)
    val lang = AppLanguage.entries.firstOrNull { it.code == saved && it.isAvailable } ?: AppLanguage.ENGLISH
    ActiveAppLanguageState.value = lang
    return lang
}

fun saveAppLanguage(context: Context, language: AppLanguage) {
    if (!language.isAvailable) return
    ActiveAppLanguageState.value = language
    context.getSharedPreferences(SIMPUL_LANG_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_APP_LANGUAGE, language.code)
        .apply()
}

/** Official Simpul Creative Apps ecosystem links (AGENTS.md §3). */
internal object SimpulEcosystemLinks {
    const val SAWERIA_URL = "https://saweria.co/simpuldevs"
    const val GITHUB_PROFILE_URL = "https://github.com/simpulcreativeapps"
    const val INSTAGRAM_URL = "https://www.instagram.com/simpulproject.id/"
    const val SUPPORT_EMAIL = "simpulcreative.apps@gmail.com"
    const val CAPCRAFT_SOURCE_URL = "https://github.com/artcraft-android/capcraft-android"
    const val CONCAT_SOURCE_URL = "https://github.com/jub0t/concat"
}

/**
 * Shared 4-Theme Surface Tokens for `Me`, `Settings`, and `About` components
 * (`Light`, `Dark`, `Expressive`, `Liquid Glass` — matching `styles.css` & `HomeScreen.kt`).
 */
internal data class SimpulHomeSurfacePalette(
    val isDark: Boolean,
    val background: Color,
    val ink: Color,
    val onInk: Color,
    val muted: Color,
    val hairline: Color,
    val tile: Color,
    val sheet: Color,
    val field: Color,
    val grabber: Color,
    val accent: Color,
    val onAccent: Color,
)

internal val CurrentSimpulSurfacePalette: SimpulHomeSurfacePalette
    @Composable
    @ReadOnlyComposable
    get() = when (ActiveStudioThemeState.value) {
        SimpulStudioTheme.LIGHT -> SimpulHomeSurfacePalette(
            isDark = false,
            background = Color(0xFFFFFFFF),
            ink = Color(0xFF11132A),
            onInk = Color.White,
            muted = Color(0xFF58607E),
            hairline = Color(0xFFE4E8F7),
            tile = Color(0xFFEEF1FB),
            sheet = Color.White,
            field = Color(0xFFEEF1FB),
            grabber = Color(0xFFCBD2F6),
            accent = Palette.Accent,
            onAccent = Palette.OnAccent,
        )
        SimpulStudioTheme.DARK -> SimpulHomeSurfacePalette(
            isDark = true,
            background = Color(0xFF070914),
            ink = Color(0xFFF4F6FF),
            onInk = Color(0xFF070914),
            muted = Color(0xFF98A3C7),
            hairline = Color(0xFF283054),
            tile = Color(0xFF101426),
            sheet = Color(0xFF101426),
            field = Color(0xFF161B33),
            grabber = Color(0xFF283054),
            accent = Palette.Accent,
            onAccent = Palette.OnAccent,
        )
        SimpulStudioTheme.EXPRESSIVE -> SimpulHomeSurfacePalette(
            isDark = false,
            background = Color(0xFFECEEFF),
            ink = Color(0xFF121033),
            onInk = Color.White,
            muted = Color(0xFF4C4B78),
            hairline = Color(0xFFD0D5FC),
            tile = Color(0xFFF8F9FF),
            sheet = Color(0xFFF8F9FF),
            field = Color(0xFFE2E6FF),
            grabber = Color(0xFFB4BCFA),
            accent = Palette.Accent,
            onAccent = Palette.OnAccent,
        )
        SimpulStudioTheme.LIQUID_GLASS -> SimpulHomeSurfacePalette(
            isDark = true,
            background = Color(0xFF081542),
            ink = Color(0xFFFFFFFF),
            onInk = Color(0xFF081542),
            muted = Color(0xFFC4D9FF),
            hairline = Color(0xFF233B82),
            tile = Color(0xFF0E1A4A),
            sheet = Color(0xFF0E1A4A),
            field = Color(0xFF16286E),
            grabber = Color(0xFF38BDF8),
            accent = Palette.Accent,
            onAccent = Palette.OnAccent,
        )
    }

@Composable
@ReadOnlyComposable
internal fun simpulText(
    sizeSp: Float,
    weight: FontWeight = FontWeight.Normal,
    color: Color = CurrentSimpulSurfacePalette.ink,
): TextStyle = TextStyle(
    color = color,
    fontSize = sizeSp.sp,
    fontWeight = weight,
)

/**
 * Prominent Top Hero Card exclusively for the `Me` tab (`docs/ME_SETTINGS_UI_UX_RESEARCH.md` §4.1):
 * - Primary filled Saweria CTA (`https://saweria.co/simpuldevs` / `DonateScreen`)
 * - 2 compact side-by-side secondary community pills (`Star on GitHub` & `@simpulproject.id`)
 * - Never duplicated inside `SettingsScreen`.
 */
@Composable
fun MeSupportHeroCard(
    onDonateClick: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenUrl: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val surface = CurrentSimpulSurfacePalette
    val activeTheme = ActiveStudioThemeState.value

    fun launchUrl(url: String, tag: String) {
        SimpulLogManager.event("support", "MeSupportHeroCard tap=$tag url=$url")
        if (onOpenUrl != null) {
            onOpenUrl(url)
        } else {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    val cardShape = RoundedCornerShape(16.dp)
    val pillRadius = if (activeTheme == SimpulStudioTheme.EXPRESSIVE) RoundedCornerShape(50) else RoundedCornerShape(10.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(surface.tile)
            .border(1.dp, surface.hairline, cardShape)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.simpulcut_brand_icon),
                contentDescription = "SimpulCut Pro",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Support Development", style = simpulText(17f, FontWeight.Bold))
                Spacer(Modifier.height(2.dp))
                Text(
                    "SimpulCut Pro is 100% Free, No Ads & Open Source forever",
                    style = simpulText(12f, FontWeight.Medium, surface.accent),
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "Built independently by SimpulDevs for mobile creators. Every edit, GPU effect, AI voice separation, and Whisper caption runs 100% locally on your phone.",
            style = simpulText(12.5f, color = surface.muted),
        )

        Spacer(Modifier.height(14.dp))

        // Primary filled Saweria CTA
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(surface.accent)
                .clickable(onClick = onDonateClick)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Glyph(LucideIcons.Heart, surface.onAccent, size = 17.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "Donate via Saweria (saweria.co/simpuldevs)",
                style = simpulText(13.5f, FontWeight.Bold, surface.onAccent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(9.dp))

        // 2 side-by-side secondary community pill buttons
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(pillRadius)
                    .background(surface.field)
                    .border(1.dp, surface.hairline, pillRadius)
                    .clickable { launchUrl(SimpulEcosystemLinks.GITHUB_PROFILE_URL, "github_star") }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Glyph(LucideIcons.Info, surface.accent, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    "Star on GitHub",
                    style = simpulText(12.5f, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                Modifier
                    .weight(1f)
                    .height(38.dp)
                    .clip(pillRadius)
                    .background(surface.field)
                    .border(1.dp, surface.hairline, pillRadius)
                    .clickable { launchUrl(SimpulEcosystemLinks.INSTAGRAM_URL, "instagram_follow") }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Glyph(LucideIcons.Lightbulb, surface.accent, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    "@simpulproject.id",
                    style = simpulText(12.5f, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Reusable Material 3 / Apple HIG Collapsible Preference Row (`▾`) with smooth
 * rotation and vertical expansion (`AnimatedVisibility` + `animateContentSize()`).
 *
 * Used in `SettingsScreen` for:
 * - `App theme` (`Light` · `Dark` · `Expressive` · `Liquid Glass`)
 * - `Preview quality (Editor)` (`Auto` · `1/1` · `1/2` · `1/4` · `1/8`)
 * - `App updates` (`Coming Soon` · `6h` / `12h` / `24h` / `Manual`)
 */
@Composable
fun CollapsiblePreferenceRow(
    icon: ImageVector,
    title: String,
    valueSummary: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier,
    showComingSoonBadge: Boolean = false,
    expandedContent: @Composable ColumnScope.() -> Unit,
) {
    val surface = CurrentSimpulSurfacePalette
    val activeTheme = ActiveStudioThemeState.value
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "CollapsibleChevronRotation",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(durationMillis = 220)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(icon, surface.accent, size = 18.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                title,
                style = simpulText(15f, FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showComingSoonBadge) {
                SimpulComingSoonPill()
                Spacer(Modifier.width(6.dp))
            }
            if (activeTheme == SimpulStudioTheme.EXPRESSIVE) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(surface.accent.copy(alpha = 0.14f))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(
                        valueSummary,
                        style = simpulText(12.5f, FontWeight.SemiBold, surface.accent),
                    )
                }
            } else {
                Text(
                    valueSummary,
                    style = simpulText(13.5f, FontWeight.Medium, surface.accent),
                )
            }
            Spacer(Modifier.width(4.dp))
            Glyph(
                image = LucideIcons.ChevronRight,
                tint = surface.accent,
                size = 18.dp,
                modifier = Modifier.rotate(chevronRotation),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(200)) + fadeIn(animationSpec = tween(180)),
            exit = shrinkVertically(animationSpec = tween(180)) + fadeOut(animationSpec = tween(140)),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                content = expandedContent,
            )
        }
    }
}

/**
 * Inline 3-Theme selector content for `CollapsiblePreferenceRow("App theme")`
 * (`Light`, `Dark`, `Expressive`).
 */
@Composable
fun ThemeSelectorDropdownContent(
    activeTheme: SimpulStudioTheme,
    onSelectTheme: (SimpulStudioTheme) -> Unit,
) {
    val surface = CurrentSimpulSurfacePalette
    Text(
        "Official Simpul Creative Apps Studio Themes (Light · Dark · Expressive)",
        style = simpulText(11.5f, color = surface.muted),
    )
    Spacer(Modifier.height(8.dp))
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SimpulStudioTheme.selectableEntries.forEach { t ->
            val selected = t == activeTheme
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) surface.accent.copy(alpha = 0.16f) else surface.field)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) surface.accent else surface.hairline,
                        shape = RoundedCornerShape(10.dp),
                    )
                    .clickable { onSelectTheme(t) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(t.previewBg)
                        .border(1.5.dp, t.previewAccent, RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        t.label,
                        style = simpulText(13.5f, if (selected) FontWeight.Bold else FontWeight.SemiBold),
                        maxLines = 1,
                    )
                    Text(
                        t.subtitle,
                        style = simpulText(11f, color = surface.muted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (selected) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(surface.accent)
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text(
                            "✓ Active",
                            style = simpulText(11f, FontWeight.Bold, surface.onAccent),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Inline 5-option Preview Quality selector content for `CollapsiblePreferenceRow("Preview quality (Editor)")`
 * (`Auto`, `1/1`, `1/2`, `1/4`, `1/8`).
 */
@Composable
fun PreviewQualityDropdownContent(
    activeScale: PreviewScale,
    onSelectScale: (PreviewScale) -> Unit,
) {
    val surface = CurrentSimpulSurfacePalette
    Text(
        "Lowers preview resolution for smooth playback on mid/budget phones. Export is always 100% full resolution.",
        style = simpulText(11.5f, color = surface.muted),
    )
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PreviewScale.entries.forEach { s ->
            val selected = s == activeScale
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) surface.accent else surface.field)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) surface.accent else surface.hairline,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelectScale(s) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    s.badge,
                    style = simpulText(
                        12f,
                        if (selected) FontWeight.Bold else FontWeight.Medium,
                        if (selected) surface.onAccent else surface.ink,
                    ),
                )
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "${activeScale.label}: ${activeScale.subtitle}",
        style = simpulText(11f, FontWeight.Medium, surface.accent),
    )
}

/**
 * Inline Language selector content for `CollapsiblePreferenceRow("Language")`
 * showing `English` (`✓ Active`) and `"More languages coming soon"` (`Bahasa Indonesia — Coming Soon`).
 */
@Composable
fun LanguageSelectorDropdownContent(
    activeLanguage: AppLanguage,
    onSelectLanguage: (AppLanguage) -> Unit,
    onComingSoonTap: (AppLanguage) -> Unit = {},
) {
    val surface = CurrentSimpulSurfacePalette
    Text(
        "Application interface language (Auto Captions speech recognition still supports Bahasa Indonesia, English & 90+ languages).",
        style = simpulText(11.5f, color = surface.muted),
    )
    Spacer(Modifier.height(8.dp))
    AppLanguage.entries.forEachIndexed { idx, lang ->
        val selected = lang == activeLanguage && lang.isAvailable
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected) surface.accent.copy(alpha = 0.16f) else surface.field)
                .border(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) surface.accent else surface.hairline,
                    shape = RoundedCornerShape(10.dp),
                )
                .clickable {
                    if (lang.isAvailable) onSelectLanguage(lang) else onComingSoonTap(lang)
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    lang.displayName,
                    style = simpulText(
                        13.5f,
                        if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        if (lang.isAvailable) surface.ink else surface.muted,
                    ),
                )
                Text(
                    lang.subtitle,
                    style = simpulText(11f, color = surface.muted),
                )
            }
            if (selected) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(surface.accent)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Text(
                        "✓ Active",
                        style = simpulText(11f, FontWeight.Bold, surface.onAccent),
                    )
                }
            } else if (!lang.isAvailable) {
                SimpulComingSoonPill()
            }
        }
        if (idx < AppLanguage.entries.lastIndex) {
            Spacer(Modifier.height(6.dp))
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "More languages coming soon — community translations welcome on GitHub!",
        style = simpulText(11f, FontWeight.Medium, surface.muted),
    )
}

/**
 * "What's new in X": what the update that is waiting brings, from the signed manifest, with a link
 * to the full release notes. Shown in Settings → App updates only while an update is known.
 */
@Composable
fun UpdateWhatsNewCard() {
    val context = LocalContext.current
    val surface = CurrentSimpulSurfacePalette
    val state by io.github.artcraftandroid.capcraft.engine.update.UpdateCheckerFramework.state.collectAsState()
    val release = when (val st = state) {
        is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.UpdateAvailable -> st.release
        is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.Downloading -> st.release
        is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.Verifying -> st.release
        is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.NeedsInstallPermission -> st.release
        is io.github.artcraftandroid.capcraft.engine.update.UpdateCheckState.ReadyToInstall -> st.release
        else -> null
    } ?: return
    val lines = remember(release) { release.highlightsFor() }
    val notes = release.notesUrl?.takeIf { it.startsWith("https://") }
    if (lines.isEmpty() && notes == null) return
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(surface.field)
            .border(1.dp, surface.hairline, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text("What's new in ${release.versionName}", style = simpulText(13f, FontWeight.SemiBold))
        lines.forEach { line ->
            Spacer(Modifier.height(4.dp))
            Row {
                Text("•", style = simpulText(12f, color = surface.muted))
                Spacer(Modifier.width(6.dp))
                Text(line, style = simpulText(12f))
            }
        }
        if (notes != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Full release notes",
                style = simpulText(12f, FontWeight.SemiBold, surface.accent),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(notes))
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                    .padding(vertical = 6.dp),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
}

/**
 * Inline App Updates controls content for `CollapsiblePreferenceRow("App updates")` (`Coming Soon` scaffold).
 */
@Composable
fun AppUpdatesDropdownContent(
    autoCheckUpdates: Boolean,
    onToggleAutoCheck: (Boolean) -> Unit,
    updateInterval: UpdateCheckInterval,
    onSelectInterval: (UpdateCheckInterval) -> Unit,
    updateChannel: UpdateChannel,
    onSelectChannel: (UpdateChannel) -> Unit,
    onCheckNow: () -> Unit,
    onOpenBetaLogin: (() -> Unit)? = null,
) {
    val surface = CurrentSimpulSurfacePalette
    UpdateWhatsNewCard()
    Text(
        "Updates come only from the official signed SimpulCut Pro release.",
        style = simpulText(11.5f, color = surface.muted),
    )
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(surface.field)
            .clickable { onToggleAutoCheck(!autoCheckUpdates) }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Auto-check updates", style = simpulText(13f, FontWeight.SemiBold))
            Text("Get a notification with sound as soon as a new version is out", style = simpulText(11f, color = surface.muted))
        }
        SimpulTogglePill(on = autoCheckUpdates)
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        UpdateCheckInterval.entries.map { it to it.short }.forEach { (interval, shortLabel) ->
            val selected = updateInterval == interval
            Box(
                Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) surface.accent else surface.field)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) surface.accent else surface.hairline,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelectInterval(interval) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    shortLabel,
                    style = simpulText(
                        11.5f,
                        if (selected) FontWeight.Bold else FontWeight.Medium,
                        if (selected) surface.onAccent else surface.ink,
                    ),
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UpdateChannel.entries.forEach { ch ->
            val selected = updateChannel == ch
            Box(
                Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) surface.accent.copy(alpha = 0.16f) else surface.field)
                    .border(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) surface.accent else surface.hairline,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelectChannel(ch) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    ch.label,
                    style = simpulText(
                        11f,
                        if (selected) FontWeight.Bold else FontWeight.Medium,
                        if (selected) surface.accent else surface.ink,
                    ),
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(surface.accent)
            .clickable(onClick = onCheckNow),
        contentAlignment = Alignment.Center,
    ) {
        Text("Check for updates", style = simpulText(13f, FontWeight.Bold, surface.onAccent))
    }
    if (onOpenBetaLogin != null) {
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(surface.field)
                .border(1.dp, surface.hairline, RoundedCornerShape(10.dp))
                .clickable(onClick = onOpenBetaLogin)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Glyph(LucideIcons.Lightbulb, surface.accent, size = 15.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                "Simpul account & beta channel",
                style = simpulText(12.5f, FontWeight.SemiBold, surface.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Compact 3-Row Creator Shortcuts Card for the `Me` tab (`Request a Feature`, `Report a Bug / Copy Debug Log` & `App Preferences & Settings`). */
@Composable
fun MeCreatorShortcutsCard(
    onDiagnosticsClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFeatureRequestClick: (() -> Unit)? = null,
) {
    val surface = CurrentSimpulSurfacePalette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(surface.tile)
            .border(1.dp, surface.hairline, RoundedCornerShape(14.dp)),
    ) {
        if (onFeatureRequestClick != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clickable(onClick = onFeatureRequestClick)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(surface.accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Lightbulb, surface.accent, size = 16.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Request a Feature", style = simpulText(14f, FontWeight.SemiBold))
                    Text("Send your ideas straight to the SimpulCut team", style = simpulText(11.5f, color = surface.muted))
                }
                Glyph(LucideIcons.ChevronRight, surface.muted, size = 18.dp)
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(surface.hairline))
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(onClick = onDiagnosticsClick)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(surface.accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.FileText, surface.accent, size = 16.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Report a Bug / Copy Debug Log", style = simpulText(14f, FontWeight.SemiBold))
                Text("1-tap Copy or Export .txt log for Beta feedback", style = simpulText(11.5f, color = surface.muted))
            }
            Glyph(LucideIcons.ChevronRight, surface.muted, size = 18.dp)
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(surface.hairline))
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(onClick = onSettingsClick)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(surface.accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Settings, surface.accent, size = 16.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("App Preferences & Settings", style = simpulText(14f, FontWeight.SemiBold))
                Text("Theme, Language, Preview quality, Updates & About", style = simpulText(11.5f, color = surface.muted))
            }
            Glyph(LucideIcons.ChevronRight, surface.muted, size = 18.dp)
        }
    }
}

/**
 * Consumer-friendly **"Request a Feature"** modal bottom sheet (`FeatureRequestSheet`).
 * Each request is saved to the local outbox first, then sent to `simpul-lapor` v2 by
 * [FeatureRequestFramework.sendPending]; unsent ones are retried when the sheet opens.
 */
@Composable
fun FeatureRequestSheet(
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
    /** Opened from a feature (Template Creator): its topic, ready to add to. */
    initialCategory: FeatureRequestCategory = FeatureRequestCategory.AI_TOOLS,
    initialTitle: String = "",
) {
    val context = LocalContext.current
    val surface = CurrentSimpulSurfacePalette
    var selectedCategory by remember { mutableStateOf(initialCategory) }
    var titleText by remember { mutableStateOf(initialTitle) }
    var descriptionText by remember { mutableStateOf("") }
    var savedRequests by remember { mutableStateOf(FeatureRequestFramework.listSavedRequests(context)) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun sendNow(announce: Boolean) {
        if (sending) return
        sending = true
        scope.launch {
            val summary = FeatureRequestFramework.sendPending(context)
            savedRequests = FeatureRequestFramework.listSavedRequests(context)
            sending = false
            if (!announce) return@launch
            when {
                summary.failed > 0 -> onMessage("Saved on your phone. It will be sent when you're back online.")
                summary.sent > 0 -> onMessage("Thanks! Your request was sent to the SimpulCut team.")
            }
        }
    }

    // anything saved earlier but not sent yet goes out when the sheet opens; sent ones get their latest status
    LaunchedEffect(Unit) {
        if (savedRequests.any { !it.isDelivered }) sendNow(announce = false)
        if (FeatureRequestFramework.refreshStatuses(context) > 0) {
            savedRequests = FeatureRequestFramework.listSavedRequests(context)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xA6000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(surface.sheet)
                .border(1.dp, surface.hairline, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .clickable(enabled = false) {}
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(38.dp, 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(surface.grabber),
            )
            Spacer(Modifier.height(12.dp))

            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(surface.accent.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Lightbulb, surface.accent, size = 19.dp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Request a Feature", style = simpulText(18f, FontWeight.Bold))
                    Text(
                        if (sending) "Sending…" else "Sent anonymously • no account needed",
                        style = simpulText(11f, FontWeight.SemiBold, surface.accent),
                    )
                }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(surface.field)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.X, surface.ink, size = 18.dp, description = "Close")
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "Have an idea for a new editing tool, AI effect, or workflow improvement? Tell us below. We only receive your title, description, app version and phone class — no name, email or contact details. If you're offline, it's kept on your phone and sent later.",
                style = simpulText(12.2f, color = surface.muted),
            )

            Spacer(Modifier.height(12.dp))

            // 1. Category Pill Selector
            Text("Category", style = simpulText(12f, FontWeight.Bold, surface.muted))
            Spacer(Modifier.height(6.dp))
            FeatureRequestCategory.entries.chunked(3).forEach { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    row.forEach { cat ->
                        val selected = cat == selectedCategory
                        Box(
                            Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (selected) surface.accent else surface.field)
                                .border(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) surface.accent else surface.hairline,
                                    shape = RoundedCornerShape(9.dp),
                                )
                                .clickable { selectedCategory = cat }
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                cat.label,
                                style = simpulText(
                                    11.5f,
                                    if (selected) FontWeight.Bold else FontWeight.Medium,
                                    if (selected) surface.onAccent else surface.ink,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            Spacer(Modifier.height(6.dp))

            // 2. Feature Title Field
            Text("Feature Title", style = simpulText(12f, FontWeight.Bold, surface.muted))
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(surface.field)
                    .border(1.dp, surface.hairline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (titleText.isEmpty()) {
                    Text(
                        "Short title for your feature idea...",
                        style = simpulText(13f, color = surface.muted.copy(alpha = 0.7f)),
                    )
                }
                BasicTextField(
                    value = titleText,
                    onValueChange = { titleText = io.github.artcraftandroid.capcraft.ui.common.SafeInput.line(it, FeatureRequestFramework.MAX_TITLE_CHARS) },
                    singleLine = true,
                    textStyle = simpulText(13.5f, FontWeight.Medium, surface.ink),
                    cursorBrush = SolidColor(surface.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(10.dp))

            // 3. Description / Use Case Field
            Text("Description / Use Case", style = simpulText(12f, FontWeight.Bold, surface.muted))
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 84.dp, max = 130.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(surface.field)
                    .border(1.dp, surface.hairline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.TopStart,
            ) {
                if (descriptionText.isEmpty()) {
                    Text(
                        "Tell us how this feature should work...",
                        style = simpulText(13f, color = surface.muted.copy(alpha = 0.7f)),
                    )
                }
                BasicTextField(
                    value = descriptionText,
                    onValueChange = { descriptionText = io.github.artcraftandroid.capcraft.ui.common.SafeInput.clean(it, FeatureRequestFramework.MAX_DESCRIPTION_CHARS) },
                    textStyle = simpulText(13f, FontWeight.Normal, surface.ink),
                    cursorBrush = SolidColor(surface.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(14.dp))

            // 4. Save Feature Request CTA
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(surface.accent)
                    .clickable(enabled = !sending) {
                        FeatureRequestFramework.saveFeatureRequest(
                            context = context,
                            category = selectedCategory,
                            rawTitle = titleText,
                            rawDescription = descriptionText,
                        ).onSuccess {
                            titleText = ""
                            descriptionText = ""
                            savedRequests = FeatureRequestFramework.listSavedRequests(context)
                            sendNow(announce = true)
                        }.onFailure { err ->
                            onMessage(err.message ?: "Please enter a title and description.")
                        }
                    }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Glyph(LucideIcons.Lightbulb, surface.onAccent, size = 17.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (sending) "Sending…" else "Send Feature Request",
                    style = simpulText(14f, FontWeight.Bold, surface.onAccent),
                )
            }

            // 6. Saved Requests Outbox List
            if (savedRequests.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Your feature requests (${savedRequests.size})",
                    style = simpulText(12.5f, FontWeight.Bold, surface.ink),
                )
                Spacer(Modifier.height(6.dp))
                savedRequests.take(5).forEach { req ->
                    SavedFeatureRequestItem(
                        payload = req,
                        onShare = { FeatureRequestFramework.shareViaEmailOrChooser(context, req) },
                        onDelete = {
                            savedRequests = FeatureRequestFramework.deleteRequest(context, req.requestId)
                            onMessage("Removed feature request")
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun SavedFeatureRequestItem(
    payload: FeatureRequestPayload,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val surface = CurrentSimpulSurfacePalette
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(surface.tile)
            .border(1.dp, surface.hairline, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(surface.accent.copy(alpha = 0.14f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    payload.category.label,
                    style = simpulText(10f, FontWeight.Bold, surface.accent),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                if (payload.isDelivered && payload.remoteId > 0) {
                    "${payload.status.badgeLabel} • #${payload.remoteId}"
                } else {
                    payload.status.badgeLabel
                },
                style = simpulText(
                    10.5f,
                    FontWeight.SemiBold,
                    if (payload.status == FeatureRequestStatus.ACCEPTED) surface.accent else surface.muted,
                ),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(LucideIcons.Trash2, surface.muted, size = 14.dp, description = "Delete request")
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(payload.title, style = simpulText(13.5f, FontWeight.Bold, surface.ink))
        Spacer(Modifier.height(2.dp))
        Text(
            payload.description,
            style = simpulText(12f, color = surface.muted),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(surface.field)
                .border(1.dp, surface.hairline, RoundedCornerShape(8.dp))
                .clickable(onClick = onShare)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Glyph(LucideIcons.Share2, surface.accent, size = 14.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                "Send via Email / Share",
                style = simpulText(12f, FontWeight.SemiBold, surface.ink),
            )
        }
    }
}

/** Explicit "Coming Soon" pill badge per AGENTS.md §2. */
@Composable
fun SimpulComingSoonPill(modifier: Modifier = Modifier) {
    val surface = CurrentSimpulSurfacePalette
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(surface.accent.copy(alpha = 0.16f))
            .border(1.dp, surface.accent.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text("Coming Soon", style = simpulText(10.5f, FontWeight.Bold, surface.accent))
    }
}

/** Compact toggle pill styled across all 4 Simpul themes. */
@Composable
fun SimpulTogglePill(on: Boolean, modifier: Modifier = Modifier) {
    val surface = CurrentSimpulSurfacePalette
    Box(
        modifier
            .size(40.dp, 24.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (on) surface.accent else surface.hairline)
            .padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape).background(Color.White))
    }
}

/**
 * "Report a bug" sheet: the user describes the problem and may (opt-in, off by default) attach the
 * recent diagnostics log, shown in full before sending. Sent to simpul-lapor v2 as kind "bug";
 * paths are redacted and nothing identifies the person. "Copy / export log" stays available.
 */
@Composable
fun ReportBugSheet(
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
    onOpenLogTools: () -> Unit,
    /** Ticks "include log" from the start (the editor's report); the user can still untick it. */
    logOnByDefault: Boolean = false,
) {
    val context = LocalContext.current
    val surface = CurrentSimpulSurfacePalette
    val scope = rememberCoroutineScope()
    var description by remember { mutableStateOf("") }
    var includeLog by remember { mutableStateOf(logOnByDefault) }
    var showLog by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val logPreview = remember(includeLog) {
        if (includeLog) {
            io.github.artcraftandroid.capcraft.diag.SimpulLogManager.tailForBugReport(io.github.artcraftandroid.capcraft.BuildConfig.VERSION_NAME)
        } else {
            ""
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xA6000000)).clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(surface.sheet)
                .border(1.dp, surface.hairline, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .clickable(enabled = false) {}
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(38.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(surface.grabber))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(LucideIcons.FileText, surface.accent, size = 20.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Report a bug", style = simpulText(18f, FontWeight.Bold))
                    Text(
                        if (sending) "Sending…" else "Sent anonymously, no account needed",
                        style = simpulText(11f, FontWeight.SemiBold, surface.accent),
                    )
                }
                Box(
                    Modifier.size(34.dp).clip(RoundedCornerShape(17.dp)).background(surface.field).clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) { Glyph(LucideIcons.X, surface.ink, size = 18.dp, description = "Close") }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "What went wrong, and what were you doing when it happened? We receive your text, the app version " +
                    "and your phone class. No name, email or contact.",
                style = simpulText(12.2f, color = surface.muted),
            )
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 160.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(surface.field)
                    .border(1.dp, surface.hairline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (description.isEmpty()) {
                    Text("For example: export stops at 80% on a 4K clip", style = simpulText(13f, color = surface.muted.copy(alpha = 0.7f)))
                }
                BasicTextField(
                    value = description,
                    onValueChange = { description = io.github.artcraftandroid.capcraft.ui.common.SafeInput.clean(it, 1_800) },
                    textStyle = simpulText(13f, FontWeight.Normal, surface.ink),
                    cursorBrush = SolidColor(surface.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(surface.field)
                    .clickable { includeLog = !includeLog }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Attach diagnostics log", style = simpulText(13f, FontWeight.SemiBold))
                    Text("Recent app messages with file paths hidden. Helps us find the cause.", style = simpulText(11f, color = surface.muted))
                }
                SimpulTogglePill(on = includeLog)
            }
            if (includeLog) {
                Text(
                    if (showLog) "Hide what will be sent" else "Show what will be sent",
                    style = simpulText(12f, FontWeight.SemiBold, surface.accent),
                    modifier = Modifier.padding(top = 6.dp).clickable { showLog = !showLog },
                )
                if (showLog) {
                    Text(
                        logPreview.ifBlank { "(the log is empty)" },
                        style = simpulText(10.5f, color = surface.muted),
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(surface.field)
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (sending) surface.accent.copy(alpha = 0.5f) else surface.accent)
                    .clickable(enabled = !sending) {
                        val text = description.trim()
                        if (text.length < 8) {
                            onMessage("Please describe the problem (at least 8 characters).")
                            return@clickable
                        }
                        sending = true
                        scope.launch {
                            val result = io.github.artcraftandroid.capcraft.engine.feedback.SimpulLaporV2FeatureRequestBridge
                                .submitBugReport(context, text, if (includeLog) logPreview else null)
                            sending = false
                            result.onSuccess { id ->
                                onMessage(
                                    io.github.artcraftandroid.capcraft.engine.feedback.SimpulLaporV2FeatureRequestBridge
                                        .sentMessage(context, id),
                                )
                                onDismiss()
                            }.onFailure {
                                io.github.artcraftandroid.capcraft.diag.SimpulLogManager.w(
                                    "bug_report",
                                    "send failed: ${it.javaClass.simpleName}: ${it.message?.take(160)}",
                                )
                                onMessage(
                                    when {
                                        io.github.artcraftandroid.capcraft.engine.net.NetErrors.isUnreachable(it) ->
                                            io.github.artcraftandroid.capcraft.engine.net.NetErrors.CANT_REACH
                                        it is java.io.IOException -> "No connection. Check your internet and try again."
                                        else -> "The report could not be sent. Please try again later."
                                    },
                                )
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(if (sending) "Sending…" else "Send bug report", style = simpulText(14f, FontWeight.Bold, surface.onAccent))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Copy or export the full log instead",
                style = simpulText(12f, FontWeight.SemiBold, surface.accent),
                modifier = Modifier.align(Alignment.CenterHorizontally).clickable(onClick = onOpenLogTools).padding(6.dp),
            )
        }
    }
}
