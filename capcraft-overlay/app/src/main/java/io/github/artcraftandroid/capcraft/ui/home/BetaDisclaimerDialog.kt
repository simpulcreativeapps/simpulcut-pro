package io.github.artcraftandroid.capcraft.ui.home

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.BuildConfig
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.SimpulStudioTheme
import io.github.artcraftandroid.capcraft.ui.Type

private const val BETA_SAWERIA_URL = "https://saweria.co/simpuldevs"
private const val BETA_INSTAGRAM_URL = "https://www.instagram.com/simpulproject.id/"

/**
 * Tracks whether the user has acknowledged the Beta Disclaimer for the current [BuildConfig.VERSION_CODE].
 *
 * Shown automatically on Home launch whenever a user freshly installs OR updates to a higher
 * `versionCode` (`savedVersionCode < BuildConfig.VERSION_CODE`).
 */
object BetaDisclaimerStore {
    const val PREFS_NAME = "simpulcut_prefs"
    const val KEY_LAST_DISCLAIMER_VERSION_CODE = "last_disclaimer_version_code"

    fun shouldShowOnLaunch(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val seenCode = prefs.getInt(KEY_LAST_DISCLAIMER_VERSION_CODE, -1)
        return seenCode < BuildConfig.VERSION_CODE
    }

    fun markAcknowledged(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_LAST_DISCLAIMER_VERSION_CODE, BuildConfig.VERSION_CODE)
            .apply()
        SimpulLogManager.event(
            "ui",
            "BetaDisclaimer acknowledged for version=${BuildConfig.VERSION_NAME} code=${BuildConfig.VERSION_CODE}",
        )
    }
}

/**
 * First-install / First-update Beta Disclaimer Modal Dialog, themed across all 4 Simpul themes
 * (`Light`, `Dark`, `Expressive`, `Liquid Glass`).
 */
@Composable
fun BetaDisclaimerDialog(
    onAcknowledge: () -> Unit,
) {
    val context = LocalContext.current
    val theme = ActiveStudioThemeState.value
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
        SimpulLogManager.event("ui", "BetaDisclaimer open url ($tag): $url")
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
            .padding(horizontal = 20.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(sheetBg)
                .border(1.dp, hairline, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Badge + Icon header
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Palette.Accent.copy(alpha = 0.16f))
                    .border(1.dp, Palette.Accent.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(LucideIcons.Sparkles, Palette.Accent, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    "BETA RELEASE · v${BuildConfig.VERSION_NAME}",
                    style = Type.Tiny.copy(color = Palette.Accent, fontSize = 11.sp),
                )
            }

            Spacer(Modifier.height(14.dp))

            Text(
                "Welcome to SimpulCut Pro Beta",
                style = Type.Title.copy(fontSize = 20.sp, color = inkColor, textAlign = TextAlign.Center),
            )

            Spacer(Modifier.height(10.dp))

            Text(
                "SimpulCut Pro (v${BuildConfig.VERSION_NAME}) is currently in active Beta development by Simpul Project / SimpulDevs. Every edit, AI speech model, and GPU render runs 100% locally on your device.",
                style = Type.Body.copy(fontSize = 13.5.sp, color = mutedColor, textAlign = TextAlign.Center),
            )

            Spacer(Modifier.height(12.dp))

            // Beta notes card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .border(1.dp, hairline, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DisclaimerBullet(
                    icon = LucideIcons.Lightbulb,
                    title = "Experimental Features & Bugs",
                    body = "You may encounter occasional bugs, preview frame drops on heavy effects, or device-specific quirks while we optimize the engine.",
                    inkColor = inkColor,
                    mutedColor = mutedColor,
                )
                DisclaimerBullet(
                    icon = LucideIcons.FileText,
                    title = "1-Tap Beta Diagnostics",
                    body = "If something fails, open Settings → Beta Diagnostics and tap Copy Log or Export Log (.txt) to share a full report with our team.",
                    inkColor = inkColor,
                    mutedColor = mutedColor,
                )
                DisclaimerBullet(
                    icon = LucideIcons.Heart,
                    title = "100% Free, Offline & Community-Driven",
                    body = "No watermarks, no subscriptions, and no cloud uploads. Your support keeps independent development alive!",
                    inkColor = inkColor,
                    mutedColor = mutedColor,
                )
            }

            Spacer(Modifier.height(16.dp))

            // Support us on Saweria
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Palette.Accent.copy(alpha = 0.22f),
                                Palette.Accent.copy(alpha = 0.10f),
                            ),
                        ),
                    )
                    .border(1.dp, Palette.Accent.copy(alpha = 0.55f), RoundedCornerShape(13.dp))
                    .clickable { openUrl(BETA_SAWERIA_URL, "saweria") }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Palette.Accent.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Heart, Palette.Accent, size = 18.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Support us on Saweria",
                        style = Type.BodyStrong.copy(fontSize = 14.sp, color = inkColor),
                    )
                    Text(
                        "saweria.co/simpuldevs · Fuel indie development",
                        style = Type.Tiny.copy(color = mutedColor),
                    )
                }
                Glyph(LucideIcons.ExternalLink, Palette.Accent, size = 16.dp)
            }

            Spacer(Modifier.height(9.dp))

            // Follow us on Instagram
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(cardBg)
                    .border(1.dp, hairline, RoundedCornerShape(13.dp))
                    .clickable { openUrl(BETA_INSTAGRAM_URL, "instagram") }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(sheetBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(LucideIcons.Sparkles, inkColor, size = 18.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Follow us on Instagram",
                        style = Type.BodyStrong.copy(fontSize = 14.sp, color = inkColor),
                    )
                    Text(
                        "@simpulproject.id · Release notes & updates",
                        style = Type.Tiny.copy(color = mutedColor),
                    )
                }
                Glyph(LucideIcons.ExternalLink, mutedColor, size = 16.dp)
            }

            Spacer(Modifier.height(16.dp))

            // Primary acknowledge button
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
                    "I Understand & Continue",
                    style = Type.BodyStrong.copy(fontSize = 15.sp, color = Palette.OnAccent),
                )
            }
        }
    }
}

@Composable
private fun DisclaimerBullet(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    inkColor: Color,
    mutedColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Palette.Accent.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Palette.Accent, size = 14.dp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.BodyStrong.copy(fontSize = 13.sp, color = inkColor))
            Spacer(Modifier.height(2.dp))
            Text(body, style = Type.Small.copy(fontSize = 12.sp, color = mutedColor))
        }
    }
}
