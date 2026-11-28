package io.github.artcraftandroid.capcraft.ui.home

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.R
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.SimpulStudioTheme
import io.github.artcraftandroid.capcraft.ui.Type

private const val BETA_SAWERIA_URL = "https://saweria.co/simpuldevs"
private const val BETA_GITHUB_URL = "https://github.com/simpulcreativeapps"
private const val BETA_INSTAGRAM_URL = "https://www.instagram.com/simpulproject.id/"

/**
 * Intent boolean extra used by automated ADB QA verification (`--ez simpul_qa_ephemeral_modal true`)
 * so automated QA runs can inspect and dismiss the modal for the current session WITHOUT marking
 * [BetaDisclaimerStore.KEY_LAST_DISCLAIMER_VERSION_CODE] as acknowledged — ensuring the real user
 * still sees the "What's New & Beta Release" modal on their own first tap after an update!
 */
const val EXTRA_QA_EPHEMERAL_MODAL = "simpul_qa_ephemeral_modal"

/**
 * Tracks whether the user has acknowledged the What's New & Beta Disclaimer modal for the current
 * [BuildConfig.VERSION_CODE].
 *
 * Shown automatically on Home launch whenever a user freshly installs OR updates to a higher
 * `versionCode` (`savedVersionCode < BuildConfig.VERSION_CODE`).
 */
object BetaDisclaimerStore {
    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_LAST_DISCLAIMER_VERSION_CODE = "last_disclaimer_version_code"

    fun lastSeenVersionCode(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_LAST_DISCLAIMER_VERSION_CODE, -1)
    }

    fun shouldShowOnLaunch(context: Context): Boolean {
        return lastSeenVersionCode(context) < BuildConfig.VERSION_CODE
    }

    fun isQaEphemeralSession(context: Context): Boolean {
        if (!BuildConfig.DEBUG) return false
        val activity = context as? Activity ?: return false
        return runCatching {
            activity.intent?.getBooleanExtra(EXTRA_QA_EPHEMERAL_MODAL, false) == true
        }.getOrDefault(false)
    }

    fun markAcknowledged(context: Context) {
        if (isQaEphemeralSession(context)) {
            SimpulLogManager.trace("BetaDisclaimerStore", "markAcknowledged") {
                "QA ephemeral session active (simpul_qa_ephemeral_modal=true) — skipping SharedPreferences persistence so user sees What's New modal!"
            }
            return
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_LAST_DISCLAIMER_VERSION_CODE, BuildConfig.VERSION_CODE)
            .apply()
        SimpulLogManager.event(
            "ui",
            "What's New & BetaDisclaimer acknowledged for version=${BuildConfig.VERSION_NAME} code=${BuildConfig.VERSION_CODE}",
        )
    }
}

/**
 * Unified **"What's New & Beta Release"** Update Modal Dialog, themed across all 4 Simpul themes
 * (`Light`, `Dark`, `Expressive`, `Liquid Glass`).
 *
 * Displays:
 * 1. Header badge: `WHAT'S NEW · v${BuildConfig.VERSION_NAME}` (`Updated to v0.0.12-beta!` or `Welcome to SimpulCut Pro Beta`).
 * 2. **What's New / Changelog Highlights Card**: Bullet-point highlights for [ReleaseChangelog.latest]
 *    plus an expandable **`Previous versions ▾`** accordion to read earlier changelogs right in the modal.
 * 3. **Concise Beta Release & 1-Tap Diagnostics Notice**.
 * 4. **Prominent Support & Donate Section**:
 *    - Primary CTA: **`Support us on Saweria`** (`https://saweria.co/simpuldevs`)
 *    - Secondary side-by-side pills: **`Star on GitHub`** (`https://github.com/simpulcreativeapps`) & **`Follow on Instagram`** (`@simpulproject.id`)
 * 5. Primary Dismiss CTA: **`Continue to SimpulCut Pro`**.
 */
@Composable
fun BetaDisclaimerDialog(
    onAcknowledge: () -> Unit,
) {
    val context = LocalContext.current
    // this dialog's buttons sit where the update banner would: it waits
    io.github.artcraftandroid.capcraft.ui.common.HoldUpdateBanner()
    val theme = ActiveStudioThemeState.value
    val seenCode = remember { BetaDisclaimerStore.lastSeenVersionCode(context) }
    val isUpdate = seenCode > 0
    val latestRelease = remember { ReleaseChangelog.latest() }
    val previousReleases = remember { ReleaseChangelog.previousReleases() }
    var showPreviousVersions by remember { mutableStateOf(false) }

    val sheetBg = when (theme) {
        SimpulStudioTheme.LIGHT -> Color(0xFFFFFFFF)
        SimpulStudioTheme.DARK -> Color(0xFF101426)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFFF8F9FF)
        SimpulStudioTheme.LIQUID_GLASS -> Color(0xFF0E1A4A)
    }
    val cardBg = when (theme) {
        SimpulStudioTheme.LIGHT -> Color(0xFFEEF1FB)
        SimpulStudioTheme.DARK -> Color(0xFF161B33)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFFE2E6FF)
        SimpulStudioTheme.LIQUID_GLASS -> Color(0xFF16286E)
    }
    val hairline = when (theme) {
        SimpulStudioTheme.LIGHT -> Color(0xFFE4E8F7)
        SimpulStudioTheme.DARK -> Color(0xFF283054)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFFD0D5FC)
        SimpulStudioTheme.LIQUID_GLASS -> Color(0xFF233B82)
    }
    val inkColor = when (theme) {
        SimpulStudioTheme.LIGHT -> Color(0xFF11132A)
        SimpulStudioTheme.DARK -> Color(0xFFF4F6FF)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFF121033)
        SimpulStudioTheme.LIQUID_GLASS -> Color(0xFFFFFFFF)
    }
    val mutedColor = when (theme) {
        SimpulStudioTheme.LIGHT -> Color(0xFF58607E)
        SimpulStudioTheme.DARK -> Color(0xFF98A3C7)
        SimpulStudioTheme.EXPRESSIVE -> Color(0xFF4C4B78)
        SimpulStudioTheme.LIQUID_GLASS -> Color(0xFFC4D9FF)
    }

    fun openUrl(url: String, tag: String) {
        SimpulLogManager.trace("BetaDisclaimerDialog", "openUrl") { "tag=$tag url=$url" }
        SimpulLogManager.event("ui", "WhatsNewModal open url ($tag): $url")
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { /* Modal: require explicit button tap */ }
            .padding(horizontal = 18.dp, vertical = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(sheetBg)
                .border(1.dp, hairline, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Official Brand Icon + Header Badge
            Image(
                painter = painterResource(R.drawable.simpulcut_brand_icon),
                contentDescription = "SimpulCut Pro",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp)),
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Palette.Accent.copy(alpha = 0.16f))
                    .border(1.dp, Palette.Accent.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    "WHAT'S NEW · v${BuildConfig.VERSION_NAME}",
                    style = Type.Tiny.copy(color = Palette.AccentInk, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                )
            }

            Spacer(Modifier.height(10.dp))

            Text(
                if (isUpdate) "Updated to SimpulCut Pro v${BuildConfig.VERSION_NAME}!"
                else "Welcome to SimpulCut Pro Beta",
                style = Type.Title.copy(fontSize = 19.sp, color = inkColor, textAlign = TextAlign.Center),
            )

            Spacer(Modifier.height(4.dp))

            Text(
                latestRelease.title,
                style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = Palette.AccentInk, textAlign = TextAlign.Center),
            )

            Spacer(Modifier.height(12.dp))

            // 2. What's New / Changelog Highlights Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .border(1.dp, hairline, RoundedCornerShape(14.dp))
                    .padding(13.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "What's New in v${latestRelease.versionName} (${latestRelease.date})",
                        style = Type.BodyStrong.copy(fontSize = 13.sp, color = inkColor),
                        modifier = Modifier.weight(1f),
                    )
                }

                latestRelease.highlights.forEach { bullet ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            "•",
                            style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.AccentInk),
                            modifier = Modifier.padding(end = 7.dp),
                        )
                        Text(
                            bullet,
                            style = Type.Small.copy(fontSize = 12.sp, color = inkColor),
                        )
                    }
                }

                if (previousReleases.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(sheetBg.copy(alpha = 0.55f))
                            .clickable { showPreviousVersions = !showPreviousVersions }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (showPreviousVersions) "Hide previous versions (${previousReleases.size})"
                            else "Previous versions (${previousReleases.size} releases)",
                            style = Type.Tiny.copy(fontSize = 11.5.sp, color = Palette.AccentInk, fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f),
                        )
                        Glyph(
                            if (showPreviousVersions) LucideIcons.ChevronDown else LucideIcons.ChevronRight,
                            Palette.Accent,
                            size = 16.dp,
                        )
                    }

                    AnimatedVisibility(
                        visible = showPreviousVersions,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            previousReleases.forEach { rel ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(sheetBg.copy(alpha = 0.65f))
                                        .border(1.dp, hairline, RoundedCornerShape(10.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        "v${rel.versionName} (${rel.date}) — ${rel.title}",
                                        style = Type.BodyStrong.copy(fontSize = 12.sp, color = Palette.AccentInk),
                                    )
                                    rel.highlights.forEach { item ->
                                        Text(
                                            "• $item",
                                            style = Type.Tiny.copy(fontSize = 11.2.sp, color = mutedColor),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 3. Concise Beta Release & Diagnostics Notice
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(cardBg)
                    .border(1.dp, hairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Glyph(LucideIcons.FileText, Palette.AccentInk, size = 16.dp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Beta Release & 1-Tap Diagnostics",
                        style = Type.BodyStrong.copy(fontSize = 12.5.sp, color = inkColor),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "100% on-device editing & AI. If you encounter any bug, open Settings → Beta Diagnostics to Copy Log or Export .txt.",
                        style = Type.Tiny.copy(fontSize = 11.3.sp, color = mutedColor),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 4. Prominent Support & Donate Section (Always Visible on Update!)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Palette.Accent.copy(alpha = 0.20f),
                                Palette.Accent.copy(alpha = 0.08f),
                            ),
                        ),
                    )
                    .border(1.dp, Palette.Accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Palette.Accent.copy(alpha = 0.24f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(LucideIcons.Heart, Palette.AccentInk, size = 17.dp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Support Independent Development",
                            style = Type.BodyStrong.copy(fontSize = 13.5.sp, color = inkColor),
                        )
                        Text(
                            "100% Free, No Ads & Open Source forever",
                            style = Type.Tiny.copy(fontSize = 11.sp, color = mutedColor),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Primary Saweria Donate CTA
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Palette.Accent)
                        .clickable { openUrl(BETA_SAWERIA_URL, "saweria") }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Glyph(LucideIcons.Heart, Palette.OnAccent, size = 16.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "Support us on Saweria (saweria.co/simpuldevs)",
                        style = Type.BodyStrong.copy(fontSize = 13.sp, color = Palette.OnAccent),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Secondary side-by-side pills: Star on GitHub & Follow on Instagram
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(sheetBg)
                            .border(1.dp, hairline, RoundedCornerShape(9.dp))
                            .clickable { openUrl(BETA_GITHUB_URL, "github_star") }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Glyph(LucideIcons.Info, Palette.AccentInk, size = 14.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "Star on GitHub",
                            style = Type.BodyStrong.copy(fontSize = 12.sp, color = inkColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(sheetBg)
                            .border(1.dp, hairline, RoundedCornerShape(9.dp))
                            .clickable { openUrl(BETA_INSTAGRAM_URL, "instagram") }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Glyph(LucideIcons.Lightbulb, Palette.AccentInk, size = 14.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "Follow on Instagram",
                            style = Type.BodyStrong.copy(fontSize = 12.sp, color = inkColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // 5. Primary Dismiss CTA
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Palette.Accent)
                    .clickable {
                        BetaDisclaimerStore.markAcknowledged(context)
                        onAcknowledge()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Continue to SimpulCut Pro",
                    style = Type.BodyStrong.copy(fontSize = 15.sp, color = Palette.OnAccent),
                )
            }
        }
    }
}
