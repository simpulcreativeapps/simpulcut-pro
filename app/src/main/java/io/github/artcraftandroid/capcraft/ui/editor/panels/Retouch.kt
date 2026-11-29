package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.lifecycle.viewModelScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.artcraftandroid.capcraft.engine.AiVisionModelDownloader
import io.github.artcraftandroid.capcraft.engine.RetouchFaceTrackResult
import io.github.artcraftandroid.capcraft.engine.RetouchFaceTracker
import io.github.artcraftandroid.capcraft.engine.diagnostics.SystemActivityMonitor
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.SmoothAnimatedProgressBar
import io.github.artcraftandroid.capcraft.ui.common.TaskSheetHeaderActions
import io.github.artcraftandroid.capcraft.ui.common.rememberSmoothProgress
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.Panel
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val RETOUCH = "capcraft.retouch"

private val RETOUCH_TABS = listOf("Skin", "Reshape", "Makeup & Hair", "Body")

private data class RetouchKnobSpec(
    val label: String,
    val key: String,
    val min: Float = 0f,
    val max: Float = 100f,
    val default: Float = 0f,
)

private data class ColorSwatchSpec(
    val name: String,
    val hue: Double,
    val previewColor: Color,
)

private val SKIN_KNOBS = listOf(
    RetouchKnobSpec("Smooth", "soften", 0f, 100f, 0f),
    RetouchKnobSpec("Brighten", "brighten", 0f, 100f, 0f),
    RetouchKnobSpec("Glow", "glow", 0f, 100f, 0f),
    RetouchKnobSpec("Skin Tone", "skin_tone", -50f, 50f, 0f),
    RetouchKnobSpec("Dark Circles", "dark_circle", 0f, 100f, 0f),
    RetouchKnobSpec("Smile Lines", "wrinkle", 0f, 100f, 0f),
    RetouchKnobSpec("Bright Eyes", "eye_bright", 0f, 100f, 0f),
    RetouchKnobSpec("Whiten Teeth", "teeth_white", 0f, 100f, 0f),
)

private val RESHAPE_KNOBS = listOf(
    RetouchKnobSpec("Slim Face", "face_slim", 0f, 100f, 0f),
    RetouchKnobSpec("V-Shape", "v_shape", 0f, 100f, 0f),
    RetouchKnobSpec("Jawline", "jaw", -50f, 50f, 0f),
    RetouchKnobSpec("Cheekbones", "cheekbone", 0f, 100f, 0f),
    RetouchKnobSpec("Chin", "chin", -50f, 50f, 0f),
    RetouchKnobSpec("Big Eyes", "eye_size", 0f, 100f, 0f),
    RetouchKnobSpec("Slim Nose", "nose_slim", 0f, 100f, 0f),
    RetouchKnobSpec("Lips", "mouth_shape", -50f, 50f, 0f),
)

private val BODY_KNOBS = listOf(
    RetouchKnobSpec("Slim Waist", "waist_slim", 0f, 100f, 0f),
    RetouchKnobSpec("Long Legs", "leg_length", 0f, 100f, 0f),
    RetouchKnobSpec("Small Head", "head_small", 0f, 100f, 0f),
)

private val LIPSTICK_SWATCHES = listOf(
    ColorSwatchSpec("Berry", 345.0, Color(0xFFC21E56)),
    ColorSwatchSpec("Coral", 10.0, Color(0xFFE55B3C)),
    ColorSwatchSpec("Rose", 355.0, Color(0xFFD9385A)),
    ColorSwatchSpec("Nude", 22.0, Color(0xFFC67D63)),
    ColorSwatchSpec("Plum", 315.0, Color(0xFF8E2464)),
)

private val HAIR_COLOR_SWATCHES = listOf(
    ColorSwatchSpec("Auburn", 18.0, Color(0xFF9E3B24)),
    ColorSwatchSpec("Honey", 38.0, Color(0xFFC98A2C)),
    ColorSwatchSpec("Ash Blonde", 50.0, Color(0xFFD6C28F)),
    ColorSwatchSpec("Rose Pink", 335.0, Color(0xFFD45087)),
    ColorSwatchSpec("Midnight Blue", 220.0, Color(0xFF2B59C3)),
    ColorSwatchSpec("Violet", 275.0, Color(0xFF7B3FE4)),
)

private val ALL_ADJUSTABLE_KEYS: Set<String> = (
    SKIN_KNOBS.map { it.key } +
        RESHAPE_KNOBS.map { it.key } +
        BODY_KNOBS.map { it.key } +
        listOf("lipstick", "lip_hue", "blush", "contour", "hair_color", "hair_hue")
    ).toSet()

/**
 * Updates one or more parameters on the clip's `capcraft.retouch` effect entry while preserving
 * any existing animated face-tracking `keys` (`face_x`, `face_y`, `face_rx`, `face_ry`, `eye_dist`, `mouth_y`).
 * Passing [updates] = null resets/removes the retouch effect from the clip.
 */
private fun updateRetouchLink(
    vm: EditorViewModel,
    clipId: String,
    updates: Map<String, Double>?,
    trackedResult: RetouchFaceTrackResult? = null,
    gesture: String? = null,
) {
    val chain = vm.clipJson(clipId)?.optJSONArray("videoEffects") ?: JSONArray()
    val next = JSONArray()
    var placed = false

    fun applyTrackAndUpdates(existingLink: JSONObject?): JSONObject {
        val link = if (existingLink != null) JSONObject(existingLink.toString()) else JSONObject().put("id", RETOUCH)
        val params = link.optJSONObject("params") ?: JSONObject().put("soften", 0.0).put("brighten", 0.0)

        // Attach cached or newly computed face tracking geometry
        val track = trackedResult ?: RetouchFaceTracker.loadCachedTrack(vm.path, clipId)
        if (track != null) {
            for ((k, v) in track.medianParams) {
                params.put(k, v)
            }
            params.put("face_mask_strict", 65.0)
            val keysObj = link.optJSONObject("keys") ?: JSONObject()
            for ((prop, pts) in track.keys) {
                val arr = JSONArray()
                for (pt in pts) {
                    arr.put(JSONObject().put("at", pt.at).put("value", pt.value))
                }
                keysObj.put(prop, arr)
            }
            link.put("keys", keysObj)
        } else {
            if (!params.has("face_x")) params.put("face_x", 50.0)
            if (!params.has("face_y")) params.put("face_y", 42.0)
            if (!params.has("face_rx")) params.put("face_rx", 20.0)
            if (!params.has("face_ry")) params.put("face_ry", 26.0)
            if (!params.has("eye_dist")) params.put("eye_dist", 9.0)
            if (!params.has("mouth_y")) params.put("mouth_y", 10.0)
            params.put("face_mask_strict", 0.0)
        }

        updates?.forEach { (k, v) ->
            params.put(k, v)
        }
        link.put("params", params)
        return link
    }

    for (i in 0 until chain.length()) {
        val link = chain.getJSONObject(i)
        if (link.optString("id") != RETOUCH) {
            next.put(link)
        } else if (updates != null || trackedResult != null) {
            next.put(applyTrackAndUpdates(link))
            placed = true
        }
    }

    if ((updates != null || trackedResult != null) && !placed) {
        next.put(applyTrackAndUpdates(null))
    }

    vm.patch(clipId, JSONObject().put("videoEffects", next), gesture)
}

/**
 * Studio Retouch 2.0 Panel (`v0.1.7-beta`):
 * - 4 tabs: **Skin**, **Reshape**, **Makeup & Hair**, **Body**
 * - Top bar with **`AI Face Track`** pill (with optional model `↓` icon, smooth `0->100%` progress,
 *   universal `—` Minimize, and `✓ Face Tracked` indicator) + **`Reset`** button.
 */
/** One editor's face tracking for Retouch: the clip being tracked, its progress, and a tick bumped when it ends. */
internal class RetouchTrackState {
    var clipId by mutableStateOf<String?>(null)
    var progress by mutableFloatStateOf(0f)
    var tick by mutableIntStateOf(0)
}

private val retouchTrackStates = java.util.WeakHashMap<EditorViewModel, RetouchTrackState>()

internal fun retouchTrackState(vm: EditorViewModel): RetouchTrackState =
    synchronized(retouchTrackStates) { retouchTrackStates.getOrPut(vm) { RetouchTrackState() } }

@Composable
fun RetouchPanel(vm: EditorViewModel) {
    val clip = vm.selectedClip ?: run { vm.panel = null; return }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableIntStateOf(0) }
    // The tracking job and its progress belong to the editor, not this sheet: minimizing or
    // closing the sheet must not drop the result.
    val track = remember(vm) { retouchTrackState(vm) }
    val tracking = track.clipId == clip.id
    val trackProgress = track.progress
    var trackStageKey by remember { mutableIntStateOf(0) }
    val modelCheckTick = track.tick
    val appContext = context.applicationContext

    val retouchLink = remember(clip.json) {
        vm.clipJson(clip.id)?.optJSONArray("videoEffects")?.let { chain ->
            (0 until chain.length()).map { chain.getJSONObject(it) }.firstOrNull { it.optString("id") == RETOUCH }
        }
    }
    val params = remember(retouchLink) { retouchLink?.optJSONObject("params") }
    val hasActiveAdjustments = remember(params) {
        if (params == null) {
            false
        } else {
            ALL_ADJUSTABLE_KEYS.any { k ->
                val defaultVal = when (k) {
                    "lip_hue" -> 350.0
                    "hair_hue" -> 25.0
                    else -> 0.0
                }
                abs(params.optDouble(k, defaultVal) - defaultVal) > 0.05
            }
        }
    }

    val isFaceTracked = remember(retouchLink, clip.id, tracking, modelCheckTick) {
        val hasKeysInEffect = retouchLink?.optJSONObject("keys")?.optJSONArray("face_x")?.let { it.length() > 0 } == true
        hasKeysInEffect || RetouchFaceTracker.hasCachedTrack(vm.path, clip.id)
    }

    val facePack = io.github.artcraftandroid.capcraft.ui.common.ModelPacks.face
    val isLandmarkerModelReady = remember(modelCheckTick, tracking, facePack.changes) {
        AiVisionModelDownloader.isFaceLandmarkerPresent(context)
    }
    // the face finder is offered with its card, never fetched on its own
    var offerFacePack by remember { mutableStateOf(false) }

    fun startFaceTrack(downloadModelFirst: Boolean) {
        if (track.clipId != null) return
        track.clipId = clip.id
        track.progress = 0.02f
        trackStageKey++

        SystemActivityMonitor.setTaskActions(
            id = RetouchFaceTracker.TASK_ID_RETOUCH_TRACK,
            onRestore = {
                vm.select(clip.id)
                vm.panel = Panel.Retouch
            },
            onCancel = {
                RetouchFaceTracker.requestCancel()
                track.clipId = null
            },
        )

        val clipJsonObj = vm.clipJson(clip.id)
        val mediaPath = RetouchFaceTracker.resolveClipMediaPath(vm.path, clip.id, clipJsonObj)
        val fallbackSourceStartUs = ((clipJsonObj?.optDouble("sourceStart", 0.0) ?: 0.0) * 1_000_000.0).toLong()
        val trimStartUs = (if (clip.sourceStartUs > 0L) clip.sourceStartUs else fallbackSourceStartUs).coerceAtLeast(0L)
        val trimEndUs = (trimStartUs + clip.durationUs.coerceAtLeast(100_000L))

        val editorScope = vm.viewModelScope
        val clipId = clip.id
        editorScope.launch {
            val result = withContext(Dispatchers.Default) {
                RetouchFaceTracker.trackClipFace(
                    context = appContext,
                    mediaPath = mediaPath,
                    clipId = clip.id,
                    projectDir = vm.path,
                    startUs = trimStartUs,
                    endUs = trimEndUs,
                    session = vm.session,
                    clipTimelineStartUs = clip.startUs,
                    downloadModelIfMissing = downloadModelFirst,
                    forceRescan = true,
                    onProgress = { frac ->
                        editorScope.launch(Dispatchers.Main) {
                            if (track.clipId == clipId) track.progress = frac
                        }
                    },
                )
            }
            val wanted = track.clipId == clipId
            track.clipId = null
            track.tick++
            if (result != null && wanted) {
                updateRetouchLink(
                    vm = vm,
                    clipId = clipId,
                    updates = emptyMap(),
                    trackedResult = result,
                    gesture = null,
                )
                vm.message = "Face tracked across ${result.sampleCount} keyframes"
            }
        }
    }

    fun minimizeTrackingToBackground() {
        if (tracking) {
            SystemActivityMonitor.setTaskMinimized(RetouchFaceTracker.TASK_ID_RETOUCH_TRACK, true)
            SystemActivityMonitor.setTaskActions(
                id = RetouchFaceTracker.TASK_ID_RETOUCH_TRACK,
                onRestore = {
                    vm.select(clip.id)
                    vm.panel = Panel.Retouch
                },
                onCancel = {
                    RetouchFaceTracker.requestCancel()
                    track.clipId = null
                },
            )
            vm.panel = null
            vm.message = "Face tracking in background…"
        } else {
            vm.panel = null
        }
    }

    PanelFrame(
        title = "Retouch",
        vm = vm,
        tall = true,
        titleOnTop = true,
        isRunningTask = tracking,
        onMinimizeTask = if (tracking) ({ minimizeTrackingToBackground() }) else null,
        onCancelTask = if (tracking) ({
            RetouchFaceTracker.requestCancel()
            track.clipId = null
        }) else null,
        left = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Reset Button
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = params != null || hasActiveAdjustments) {
                            updateRetouchLink(vm, clip.id, updates = null, trackedResult = null, gesture = null)
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tint = if (params != null || hasActiveAdjustments) Palette.DockText else Palette.Disabled
                    Glyph(LucideIcons.RotateCcw, tint, size = 15.dp)
                    Spacer(Modifier.width(4.dp))
                    Text("Reset", style = Type.Small.copy(color = tint, fontSize = 12.sp))
                }

                // AI Face Track Pill
                Row(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            if (isFaceTracked) Palette.Accent.copy(alpha = 0.18f)
                            else Palette.Card,
                        )
                        .border(
                            width = 1.dp,
                            color = if (isFaceTracked) Palette.AccentInk else Palette.Field,
                            shape = RoundedCornerShape(7.dp),
                        )
                        .clickable(enabled = !tracking) {
                            if (isLandmarkerModelReady) startFaceTrack(downloadModelFirst = false) else offerFacePack = true
                        }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(
                        image = if (isFaceTracked) LucideIcons.Check else LucideIcons.Crosshair,
                        tint = if (isFaceTracked) Palette.AccentInk else Palette.DockText,
                        size = 13.dp,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (isFaceTracked) "Face Tracked" else "AI Face Track",
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            color = if (isFaceTracked) Palette.AccentInk else Palette.Text,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    if (!isLandmarkerModelReady) {
                        Spacer(Modifier.width(5.dp))
                        Glyph(
                            image = LucideIcons.Download,
                            tint = Palette.AccentInk,
                            size = 12.dp,
                            description = "Download model",
                        )
                    }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            if (offerFacePack && !isLandmarkerModelReady) {
                io.github.artcraftandroid.capcraft.ui.common.PackRow(facePack, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            // ── Smooth Progress Banner while AI Face Tracking is running ──
            AnimatedVisibility(
                visible = tracking,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                val smoothTrackProgress = rememberSmoothProgress(
                    targetProgress = trackProgress,
                    active = tracking,
                    stageKey = trackStageKey,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Palette.Card)
                        .border(1.dp, Palette.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Tracking face landmarks… ${(smoothTrackProgress * 100f).roundToInt()}%",
                            style = Type.Tiny.copy(
                                fontSize = 11.5.sp,
                                color = Palette.Text,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        TaskSheetHeaderActions(
                            isRunning = true,
                            onMinimize = { minimizeTrackingToBackground() },
                            onCloseOrCancel = {
                                RetouchFaceTracker.requestCancel()
                                track.clipId = null
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    SmoothAnimatedProgressBar(
                        progress = trackProgress,
                        height = 4.dp,
                        cornerRadius = 2.dp,
                        trackColor = Palette.Field,
                        fillColor = Palette.AccentInk,
                        active = tracking,
                        stageKey = trackStageKey,
                    )
                }
            }

            // ── 4-Tab Bar: Skin | Reshape | Makeup & Hair | Body ──
            Tabs(
                labels = RETOUCH_TABS,
                selected = activeTab,
                onSelect = { activeTab = it },
            )

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Palette.CardPressed),
            )

            // ── Scrollable Tab Content ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (activeTab) {
                    0 -> {
                        SKIN_KNOBS.forEach { knob ->
                            key(knob.key) {
                                RetouchKnobSlider(
                                    vm = vm,
                                    clipId = clip.id,
                                    spec = knob,
                                    currentValue = params?.optDouble(knob.key, knob.default.toDouble()) ?: knob.default.toDouble(),
                                )
                            }
                        }
                    }
                    1 -> {
                        RESHAPE_KNOBS.forEach { knob ->
                            key(knob.key) {
                                RetouchKnobSlider(
                                    vm = vm,
                                    clipId = clip.id,
                                    spec = knob,
                                    currentValue = params?.optDouble(knob.key, knob.default.toDouble()) ?: knob.default.toDouble(),
                                )
                            }
                        }
                    }
                    2 -> {
                        // Lipstick Intensity + 5 Color Swatches
                        val currentLipHue = params?.optDouble("lip_hue", 345.0) ?: 345.0
                        RetouchKnobSlider(
                            vm = vm,
                            clipId = clip.id,
                            spec = RetouchKnobSpec("Lipstick", "lipstick", 0f, 100f, 0f),
                            currentValue = params?.optDouble("lipstick", 0.0) ?: 0.0,
                        )
                        SwatchSelectorRow(
                            title = "Shade",
                            swatches = LIPSTICK_SWATCHES,
                            selectedHue = currentLipHue,
                            onSelect = { swatch ->
                                val currentLip = params?.optDouble("lipstick", 0.0) ?: 0.0
                                val nextUpdates = linkedMapOf("lip_hue" to swatch.hue)
                                if (currentLip < 5.0) {
                                    nextUpdates["lipstick"] = 45.0
                                }
                                updateRetouchLink(
                                    vm = vm,
                                    clipId = clip.id,
                                    updates = nextUpdates,
                                    gesture = "retouch-lip_hue",
                                )
                                vm.endGesture()
                            },
                        )

                        Spacer(Modifier.height(2.dp))

                        RetouchKnobSlider(
                            vm = vm,
                            clipId = clip.id,
                            spec = RetouchKnobSpec("Blush", "blush", 0f, 100f, 0f),
                            currentValue = params?.optDouble("blush", 0.0) ?: 0.0,
                        )
                        RetouchKnobSlider(
                            vm = vm,
                            clipId = clip.id,
                            spec = RetouchKnobSpec("Contour", "contour", 0f, 100f, 0f),
                            currentValue = params?.optDouble("contour", 0.0) ?: 0.0,
                        )

                        Spacer(Modifier.height(2.dp))

                        // Hair Color Intensity + 6 Color Swatches
                        val currentHairHue = params?.optDouble("hair_hue", 18.0) ?: 18.0
                        RetouchKnobSlider(
                            vm = vm,
                            clipId = clip.id,
                            spec = RetouchKnobSpec("Hair Color", "hair_color", 0f, 100f, 0f),
                            currentValue = params?.optDouble("hair_color", 0.0) ?: 0.0,
                        )
                        SwatchSelectorRow(
                            title = "Tone",
                            swatches = HAIR_COLOR_SWATCHES,
                            selectedHue = currentHairHue,
                            onSelect = { swatch ->
                                val currentHair = params?.optDouble("hair_color", 0.0) ?: 0.0
                                val nextUpdates = linkedMapOf("hair_hue" to swatch.hue)
                                if (currentHair < 5.0) {
                                    nextUpdates["hair_color"] = 45.0
                                }
                                updateRetouchLink(
                                    vm = vm,
                                    clipId = clip.id,
                                    updates = nextUpdates,
                                    gesture = "retouch-hair_hue",
                                )
                                vm.endGesture()
                            },
                        )
                    }
                    else -> {
                        BODY_KNOBS.forEach { knob ->
                            key(knob.key) {
                                RetouchKnobSlider(
                                    vm = vm,
                                    clipId = clip.id,
                                    spec = knob,
                                    currentValue = params?.optDouble(knob.key, knob.default.toDouble()) ?: knob.default.toDouble(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RetouchKnobSlider(
    vm: EditorViewModel,
    clipId: String,
    spec: RetouchKnobSpec,
    currentValue: Double,
) {
    var held by remember(clipId, spec.key) { mutableStateOf<Float?>(null) }
    val displayVal = held ?: currentValue.toFloat().coerceIn(spec.min, spec.max)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = spec.label,
            style = Type.Small.copy(fontSize = 12.5.sp, color = Palette.DockText),
            modifier = Modifier.width(88.dp),
            maxLines = 1,
        )
        CapSlider(
            value = displayVal,
            range = spec.min..spec.max,
            label = { v ->
                val iv = v.roundToInt()
                if (spec.min < 0f && iv > 0) "+$iv" else "$iv"
            },
            onChange = { nextVal ->
                held = nextVal
                updateRetouchLink(
                    vm = vm,
                    clipId = clipId,
                    updates = mapOf(spec.key to nextVal.roundToInt().toDouble()),
                    gesture = "retouch-${spec.key}",
                )
            },
            onDone = {
                held = null
                vm.endGesture()
            },
            modifier = Modifier.weight(1f),
        )
        Text(
            text = displayVal.roundToInt().let { iv ->
                if (spec.min < 0f && iv > 0) "+$iv" else "$iv"
            },
            style = Type.Tiny.copy(
                fontSize = 11.5.sp,
                color = if (abs(displayVal - spec.default) > 0.5f) Palette.AccentInk else Palette.TextSecondary,
                fontWeight = if (abs(displayVal - spec.default) > 0.5f) FontWeight.Bold else FontWeight.Normal,
            ),
            modifier = Modifier
                .width(34.dp)
                .padding(start = 6.dp),
        )
    }
}

@Composable
private fun SwatchSelectorRow(
    title: String,
    swatches: List<ColorSwatchSpec>,
    selectedHue: Double,
    onSelect: (ColorSwatchSpec) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = Type.Tiny.copy(fontSize = 11.5.sp, color = Palette.TextSecondary),
            modifier = Modifier.width(88.dp),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            swatches.forEach { swatch ->
                val isSelected = abs(swatch.hue - selectedHue) < 6.0
                Row(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isSelected) Palette.Accent.copy(alpha = 0.16f) else Palette.Card)
                        .border(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) Palette.AccentInk else Palette.Field,
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clickable { onSelect(swatch) }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(swatch.previewColor)
                            .border(1.dp, Color(0x66FFFFFF), CircleShape),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = swatch.name,
                        style = Type.Tiny.copy(
                            fontSize = 11.sp,
                            color = if (isSelected) Palette.AccentInk else Palette.Text,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        ),
                    )
                }
            }
        }
    }
}
