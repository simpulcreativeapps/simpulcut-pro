package com.simpul.cut.model

import com.simpul.cut.engine.NativeEngine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Clean-Room Multi-Track NLE Project Draft & Timeline Data Models for **SimpulCut** (MIT License).
 *
 * Compatible with `.simpulcut` JSON draft schema (`SIMPULCUT_DRAFT_VERSION = 1`).
 */

enum class AspectRatioOption(
    val label: String,
    val subtitle: String,
    val widthRatio: Int,
    val heightRatio: Int,
    val jsonKey: String
) {
    VERTICAL_9_16("9:16", "TikTok / Reels", 9, 16, "Vertical9x16"),
    LANDSCAPE_16_9("16:9", "YouTube / 4K", 16, 9, "Landscape16x9"),
    SQUARE_1_1("1:1", "Instagram Feed", 1, 1, "Square1x1"),
    PORTRAIT_4_5("4:5", "Portrait Post", 4, 5, "Portrait4x5");

    val aspectFloat: Float
        get() = widthRatio.toFloat() / heightRatio.toFloat()

    fun dimensionsForShortEdge(shortEdge: Int): Pair<Int, Int> = when (this) {
        VERTICAL_9_16 -> Pair(shortEdge, (shortEdge * 16) / 9)
        LANDSCAPE_16_9 -> Pair((shortEdge * 16) / 9, shortEdge)
        SQUARE_1_1 -> Pair(shortEdge, shortEdge)
        PORTRAIT_4_5 -> Pair(shortEdge, (shortEdge * 5) / 4)
    }

    companion object {
        fun fromJsonKey(key: String): AspectRatioOption =
            entries.firstOrNull { it.jsonKey.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true) }
                ?: VERTICAL_9_16
    }
}

enum class TrackKind(val displayName: String, val jsonKey: String) {
    VIDEO("Video", "video"),
    TEXT("Text & Captions", "text"),
    AUDIO("Audio & BGM", "audio"),
    STICKER("Stickers", "sticker");

    companion object {
        fun fromJsonKey(key: String): TrackKind =
            entries.firstOrNull { it.jsonKey.equals(key, ignoreCase = true) } ?: VIDEO
    }
}

enum class FilterPresetOption(
    val code: Int,
    val displayName: String,
    val badgeColorHex: Long
) {
    NONE(NativeEngine.PRESET_NONE, "Original", 0xFF546E7A),
    TEAL_ORANGE(NativeEngine.PRESET_CINEMATIC_TEAL_ORANGE, "Teal & Orange", 0xFF00ACC1),
    VINTAGE_FILM(NativeEngine.PRESET_VINTAGE_FILM, "Vintage 35mm", 0xFFD4A373),
    NOIR_BW(NativeEngine.PRESET_NOIR_BW, "Noir B&W", 0xFF757575),
    CYBERPUNK(NativeEngine.PRESET_CYBERPUNK, "Cyberpunk", 0xFFD500F9),
    WARM_SUNSET(NativeEngine.PRESET_WARM_SUNSET, "Golden Hour", 0xFFFF7043),
    COOL_NORDIC(NativeEngine.PRESET_COOL_NORDIC, "Nordic Ice", 0xFF42A5F5),
    HIGH_CONTRAST(NativeEngine.PRESET_HIGH_CONTRAST_POP, "Cinema Pop", 0xFFFFCA28);

    companion object {
        fun fromCode(code: Int): FilterPresetOption =
            entries.firstOrNull { it.code == code } ?: NONE
    }
}

enum class TransitionOption(
    val jsonKey: String,
    val displayName: String
) {
    NONE("none", "None"),
    CROSS_FADE("cross_fade", "Cross Dissolve"),
    SLIDE_LEFT("slide_left", "Slide Left"),
    SLIDE_RIGHT("slide_right", "Slide Right"),
    ZOOM_IN("zoom_in", "Zoom Burst"),
    DIP_TO_BLACK("dip_to_black", "Dip to Black");

    companion object {
        fun fromJsonKey(key: String): TransitionOption =
            entries.firstOrNull { it.jsonKey.equals(key, ignoreCase = true) } ?: NONE
    }
}

enum class OverlayAnimationOption(
    val jsonKey: String,
    val displayName: String
) {
    NONE("none", "None"),
    POP_BOUNCE("pop_bounce", "Pop Bounce"),
    FADE_IN("fade_in", "Smooth Fade"),
    SLIDE_UP("slide_up", "Slide Up"),
    TYPEWRITER("typewriter", "Typewriter"),
    ZOOM_OUT("zoom_out", "Zoom Out");

    companion object {
        fun fromJsonKey(key: String): OverlayAnimationOption =
            entries.firstOrNull { it.jsonKey.equals(key, ignoreCase = true) } ?: NONE
    }
}

enum class EasingOption(
    val modeCode: Int,
    val displayName: String
) {
    LINEAR(NativeEngine.EASING_LINEAR, "Linear"),
    EASE_IN(NativeEngine.EASING_EASE_IN, "Ease In"),
    EASE_OUT(NativeEngine.EASING_EASING_OUT_COMPAT, "Ease Out"),
    EASE_IN_OUT(NativeEngine.EASING_EASE_IN_OUT, "Ease In/Out"),
    CUBIC_BEZIER(NativeEngine.EASING_CUBIC_BEZIER, "Cubic Bezier"),
    SPRING(NativeEngine.EASING_SPRING, "Damped Spring");

    companion object {
        fun fromCode(code: Int): EasingOption =
            entries.firstOrNull { it.modeCode == code } ?: EASE_IN_OUT
    }
}

private val NativeEngine.EASING_EASING_OUT_COMPAT: Int
    get() = NativeEngine.EASING_EASE_OUT

data class ColorGradeState(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val exposure: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val sharpen: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val brilliance: Float = 0f,
    val fade: Float = 0f,
    val vignette: Float = 0f,
    val grain: Float = 0f,
    val hslHueShift: Float = 0f,
    val presetCode: Int = NativeEngine.PRESET_NONE,
    val presetIntensity: Float = 0.85f
) {
    fun computeMatrix4x5(): FloatArray = NativeEngine.computeColorMatrix(
        brightness = brightness,
        contrast = contrast,
        saturation = saturation,
        exposure = exposure,
        temperature = temperature,
        tint = tint,
        presetCode = presetCode,
        presetIntensity = presetIntensity,
        highlights = highlights,
        shadows = shadows,
        brilliance = brilliance,
        fade = fade,
        hslHueShift = hslHueShift
    )

    /**
     * 3x3 Unsharp-Mask Convolution Kernel delegated to `NativeEngine.computeSharpenKernel3x3`.
     */
    fun computeSharpenKernel3x3(): FloatArray = NativeEngine.computeSharpenKernel3x3(sharpen)
}

data class AudioClipState(
    val volume: Float = 1.0f,
    val muted: Boolean = false,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    val fadeCurveMode: Int = NativeEngine.FADE_EQUAL_POWER,
    val speed: Float = 1.0f,
    val pitchSemitones: Float = 0.0f
)

data class ClipKeyframe(
    val timeUs: Long,
    val transform: NativeEngine.Transform2D,
    val easingMode: Int = NativeEngine.EASING_EASE_IN_OUT
)

data class TextOverlayStyleState(
    val text: String = "SimpulCut Caption",
    val fontSizeSp: Float = 26f,
    val textColorArgb: Long = 0xFFFFFFFFL,
    val backgroundColorArgb: Long = 0x99000000L,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val animIn: OverlayAnimationOption = OverlayAnimationOption.POP_BOUNCE,
    val animOut: OverlayAnimationOption = OverlayAnimationOption.FADE_IN,
    val animDurationUs: Long = 300_000L
)

data class TimelineClip(
    val id: Long,
    val trackId: Long,
    val trackKind: TrackKind,
    val label: String,
    val sourceUri: String = "",
    val timelineStartUs: Long,
    val durationUs: Long,
    val sourceInUs: Long = 0L,
    val sourceOutUs: Long = durationUs,
    val reversed: Boolean = false,
    val accentColorArgb: Long = 0xFF00E5FFL,
    val baseTransform: NativeEngine.Transform2D = NativeEngine.Transform2D(),
    val keyframes: List<ClipKeyframe> = emptyList(),
    val colorGrade: ColorGradeState = ColorGradeState(),
    val audioState: AudioClipState = AudioClipState(),
    val transitionIn: TransitionOption = TransitionOption.NONE,
    val transitionDurationUs: Long = 350_000L,
    val textStyle: TextOverlayStyleState = TextOverlayStyleState(),
    val stickerGlyph: String = "✨"
) {
    val timelineEndUs: Long
        get() = timelineStartUs + max(50_000L, durationUs)

    fun isActiveAt(playheadUs: Long): Boolean =
        playheadUs in timelineStartUs until timelineEndUs

    fun evaluateTransformAt(playheadUs: Long): NativeEngine.Transform2D {
        val localUs = (playheadUs - timelineStartUs).coerceIn(0L, durationUs)
        val sorted = keyframes.sortedBy { it.timeUs }
        var tf = when {
            sorted.isEmpty() -> baseTransform
            sorted.size == 1 || localUs <= sorted.first().timeUs -> sorted.first().transform
            localUs >= sorted.last().timeUs -> sorted.last().transform
            else -> {
                var result = sorted.last().transform
                for (i in 0 until sorted.size - 1) {
                    val k0 = sorted[i]
                    val k1 = sorted[i + 1]
                    if (localUs in k0.timeUs..k1.timeUs) {
                        val span = max(1L, k1.timeUs - k0.timeUs)
                        val progress = (localUs - k0.timeUs).toFloat() / span.toFloat()
                        result = NativeEngine.interpolateTransform(
                            start = k0.transform,
                            end = k1.transform,
                            progress = progress,
                            easingMode = k0.easingMode
                        )
                        break
                    }
                }
                result
            }
        }

        // Apply entry transition modulation
        if (transitionIn != TransitionOption.NONE && transitionDurationUs > 0L && localUs < transitionDurationUs) {
            val rawP = (localUs.toFloat() / transitionDurationUs.toFloat()).coerceIn(0f, 1f)
            val eased = NativeEngine.evaluateEasing(NativeEngine.EASING_EASE_OUT, rawP)
            tf = when (transitionIn) {
                TransitionOption.CROSS_FADE, TransitionOption.DIP_TO_BLACK ->
                    tf.copy(opacity = (tf.opacity * eased).coerceIn(0f, 1f))
                TransitionOption.SLIDE_LEFT ->
                    tf.copy(posX = tf.posX + (1f - eased) * 0.45f, opacity = (tf.opacity * eased).coerceIn(0f, 1f))
                TransitionOption.SLIDE_RIGHT ->
                    tf.copy(posX = tf.posX - (1f - eased) * 0.45f, opacity = (tf.opacity * eased).coerceIn(0f, 1f))
                TransitionOption.ZOOM_IN -> {
                    val scaleFactor = 0.55f + 0.45f * eased
                    tf.copy(
                        scaleX = tf.scaleX * scaleFactor,
                        scaleY = tf.scaleY * scaleFactor,
                        opacity = (tf.opacity * eased).coerceIn(0f, 1f)
                    )
                }
                TransitionOption.NONE -> tf
            }
        }

        return tf
    }

    fun evaluateAudioGainAt(playheadUs: Long): Float {
        if (!isActiveAt(playheadUs)) return 0f
        val localUs = (playheadUs - timelineStartUs).coerceIn(0L, durationUs)
        return NativeEngine.computeAudioEnvelopeGain(
            volume = audioState.volume,
            muted = audioState.muted,
            fadeInUs = audioState.fadeInUs,
            fadeOutUs = audioState.fadeOutUs,
            fadeCurveMode = audioState.fadeCurveMode,
            localTimeUs = localUs,
            clipDurationUs = durationUs
        )
    }
}

data class TimelineTrack(
    val id: Long,
    val name: String,
    val kind: TrackKind,
    val muted: Boolean = false,
    val locked: Boolean = false,
    val hidden: Boolean = false,
    val clips: List<TimelineClip> = emptyList()
) {
    val durationUs: Long
        get() = clips.maxOfOrNull { it.timelineEndUs } ?: 0L
}

data class ExportConfig(
    val resolutionShortEdge: Int = 1080,
    val fps: Int = 30,
    val bitrateMbps: Int = 16,
    val useHevc: Boolean = false
) {
    val resolutionLabel: String
        get() = when (resolutionShortEdge) {
            720 -> "720p HD"
            2160 -> "4K UHD"
            else -> "1080p FHD"
        }
}

data class ProjectDraft(
    val version: Int = 1,
    val projectId: String,
    val title: String,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    val aspectRatio: AspectRatioOption = AspectRatioOption.VERTICAL_9_16,
    val playheadUs: Long = 0L,
    val magneticSnapEnabled: Boolean = true,
    val rippleEditEnabled: Boolean = true,
    val snapThresholdUs: Long = 120_000L,
    val exportConfig: ExportConfig = ExportConfig(),
    val tracks: List<TimelineTrack> = defaultTracks(),
    val nextId: Long = 200L
) {
    val totalDurationUs: Long
        get() = max(1_000_000L, tracks.filter { !it.hidden }.maxOfOrNull { it.durationUs } ?: 0L)

    fun allSnapAnchorsUs(excludeClipId: Long? = null): LongArray {
        val anchors = mutableListOf(0L, playheadUs)
        for (track in tracks) {
            if (track.hidden) continue
            for (clip in track.clips) {
                if (clip.id == excludeClipId) continue
                anchors.add(clip.timelineStartUs)
                anchors.add(clip.timelineEndUs)
                for (kf in clip.keyframes) {
                    anchors.add(clip.timelineStartUs + kf.timeUs)
                }
            }
        }
        return anchors.toLongArray()
    }

    fun toJsonString(): String {
        val root = JSONObject()
        root.put("version", version)
        root.put("project_id", projectId)
        root.put("title", title)
        root.put("updated_at_epoch_ms", updatedAtEpochMs)
        root.put("aspect_ratio", aspectRatio.jsonKey)
        root.put("playhead_us", playheadUs)
        root.put("magnetic_snap_enabled", magneticSnapEnabled)
        root.put("ripple_edit_enabled", rippleEditEnabled)
        root.put("snap_threshold_us", snapThresholdUs)
        root.put("next_id", nextId)

        val expObj = JSONObject().apply {
            put("resolution_p", exportConfig.resolutionShortEdge)
            put("fps", exportConfig.fps)
            put("bitrate_mbps", exportConfig.bitrateMbps)
            put("use_hevc", exportConfig.useHevc)
        }
        root.put("export_settings", expObj)

        val tracksArr = JSONArray()
        for (track in tracks) {
            val tObj = JSONObject().apply {
                put("id", track.id)
                put("name", track.name)
                put("kind", track.kind.jsonKey)
                put("muted", track.muted)
                put("locked", track.locked)
                put("hidden", track.hidden)
            }
            val clipsArr = JSONArray()
            for (clip in track.clips) {
                val cObj = JSONObject().apply {
                    put("id", clip.id)
                    put("track_id", clip.trackId)
                    put("track_kind", clip.trackKind.jsonKey)
                    put("label", clip.label)
                    put("source_uri", clip.sourceUri)
                    put("timeline_start_us", clip.timelineStartUs)
                    put("duration_us", clip.durationUs)
                    put("source_in_us", clip.sourceInUs)
                    put("source_out_us", clip.sourceOutUs)
                    put("reversed", clip.reversed)
                    put("accent_color_argb", clip.accentColorArgb)
                    put("transition_in", clip.transitionIn.jsonKey)
                    put("transition_duration_us", clip.transitionDurationUs)
                    put("sticker_glyph", clip.stickerGlyph)
                    put("base_transform", transformToJson(clip.baseTransform))
                    put("color", JSONObject().apply {
                        put("brightness", clip.colorGrade.brightness.toDouble())
                        put("contrast", clip.colorGrade.contrast.toDouble())
                        put("saturation", clip.colorGrade.saturation.toDouble())
                        put("exposure", clip.colorGrade.exposure.toDouble())
                        put("temperature", clip.colorGrade.temperature.toDouble())
                        put("tint", clip.colorGrade.tint.toDouble())
                        put("sharpen", clip.colorGrade.sharpen.toDouble())
                        put("highlights", clip.colorGrade.highlights.toDouble())
                        put("shadows", clip.colorGrade.shadows.toDouble())
                        put("brilliance", clip.colorGrade.brilliance.toDouble())
                        put("fade", clip.colorGrade.fade.toDouble())
                        put("vignette", clip.colorGrade.vignette.toDouble())
                        put("grain", clip.colorGrade.grain.toDouble())
                        put("hsl_hue_shift", clip.colorGrade.hslHueShift.toDouble())
                        put("preset_code", clip.colorGrade.presetCode)
                        put("preset_intensity", clip.colorGrade.presetIntensity.toDouble())
                    })
                    put("audio", JSONObject().apply {
                        put("volume", clip.audioState.volume.toDouble())
                        put("muted", clip.audioState.muted)
                        put("fade_in_us", clip.audioState.fadeInUs)
                        put("fade_out_us", clip.audioState.fadeOutUs)
                        put("fade_curve_mode", clip.audioState.fadeCurveMode)
                        put("speed", clip.audioState.speed.toDouble())
                        put("pitch_semitones", clip.audioState.pitchSemitones.toDouble())
                    })
                    put("text_style", JSONObject().apply {
                        put("text", clip.textStyle.text)
                        put("font_size_sp", clip.textStyle.fontSizeSp.toDouble())
                        put("text_color_argb", clip.textStyle.textColorArgb)
                        put("background_color_argb", clip.textStyle.backgroundColorArgb)
                        put("bold", clip.textStyle.bold)
                        put("italic", clip.textStyle.italic)
                        put("anim_in", clip.textStyle.animIn.jsonKey)
                        put("anim_out", clip.textStyle.animOut.jsonKey)
                        put("anim_duration_us", clip.textStyle.animDurationUs)
                    })
                    val kfArr = JSONArray()
                    for (kf in clip.keyframes) {
                        kfArr.put(JSONObject().apply {
                            put("time_us", kf.timeUs)
                            put("easing_mode", kf.easingMode)
                            put("transform", transformToJson(kf.transform))
                        })
                    }
                    put("keyframes", kfArr)
                }
                clipsArr.put(cObj)
            }
            tObj.put("clips", clipsArr)
            tracksArr.put(tObj)
        }
        root.put("tracks", tracksArr)
        return root.toString(2)
    }

    companion object {
        fun defaultTracks(): List<TimelineTrack> = listOf(
            TimelineTrack(id = 1L, name = "Main Video", kind = TrackKind.VIDEO),
            TimelineTrack(id = 2L, name = "Text & Captions", kind = TrackKind.TEXT),
            TimelineTrack(id = 3L, name = "Audio & BGM", kind = TrackKind.AUDIO),
            TimelineTrack(id = 4L, name = "Stickers & FX", kind = TrackKind.STICKER)
        )

        fun createDemoProject(
            projectId: String = "simpulcut-demo-${System.currentTimeMillis()}",
            title: String = "Neon Cyber Reel • SimpulCut Demo"
        ): ProjectDraft {
            val videoTrack = TimelineTrack(
                id = 1L,
                name = "Main Video",
                kind = TrackKind.VIDEO,
                clips = listOf(
                    TimelineClip(
                        id = 101L,
                        trackId = 1L,
                        trackKind = TrackKind.VIDEO,
                        label = "Neon Skyline Intro",
                        sourceUri = "simpulcut://procedural/neon_skyline",
                        timelineStartUs = 0L,
                        durationUs = 3_500_000L,
                        accentColorArgb = 0xFF00E5FFL,
                        colorGrade = ColorGradeState(
                            contrast = 0.14f,
                            saturation = 0.18f,
                            temperature = 0.08f,
                            vignette = 0.22f,
                            presetCode = NativeEngine.PRESET_CINEMATIC_TEAL_ORANGE,
                            presetIntensity = 0.8f
                        ),
                        keyframes = listOf(
                            ClipKeyframe(
                                timeUs = 0L,
                                transform = NativeEngine.Transform2D(scaleX = 1.0f, scaleY = 1.0f),
                                easingMode = NativeEngine.EASING_EASE_IN_OUT
                            ),
                            ClipKeyframe(
                                timeUs = 3_500_000L,
                                transform = NativeEngine.Transform2D(scaleX = 1.16f, scaleY = 1.16f, posY = -0.04f),
                                easingMode = NativeEngine.EASING_EASE_IN_OUT
                            )
                        )
                    ),
                    TimelineClip(
                        id = 102L,
                        trackId = 1L,
                        trackKind = TrackKind.VIDEO,
                        label = "Cyber Drift Cut",
                        sourceUri = "simpulcut://procedural/cyber_drift",
                        timelineStartUs = 3_500_000L,
                        durationUs = 3_500_000L,
                        accentColorArgb = 0xFF7C4DFFL,
                        transitionIn = TransitionOption.CROSS_FADE,
                        transitionDurationUs = 450_000L,
                        colorGrade = ColorGradeState(
                            brightness = 0.05f,
                            contrast = 0.20f,
                            saturation = 0.24f,
                            presetCode = NativeEngine.PRESET_CYBERPUNK,
                            presetIntensity = 0.85f
                        )
                    ),
                    TimelineClip(
                        id = 103L,
                        trackId = 1L,
                        trackKind = TrackKind.VIDEO,
                        label = "Sunset Horizon Outro",
                        sourceUri = "simpulcut://procedural/sunset_outro",
                        timelineStartUs = 7_000_000L,
                        durationUs = 3_000_000L,
                        accentColorArgb = 0xFFFF7043L,
                        transitionIn = TransitionOption.ZOOM_IN,
                        transitionDurationUs = 400_000L,
                        colorGrade = ColorGradeState(
                            temperature = 0.25f,
                            vignette = 0.30f,
                            presetCode = NativeEngine.PRESET_WARM_SUNSET,
                            presetIntensity = 0.8f
                        )
                    )
                )
            )

            val textTrack = TimelineTrack(
                id = 2L,
                name = "Text & Captions",
                kind = TrackKind.TEXT,
                clips = listOf(
                    TimelineClip(
                        id = 104L,
                        trackId = 2L,
                        trackKind = TrackKind.TEXT,
                        label = "SIMPULCUT • 60FPS NLE",
                        timelineStartUs = 300_000L,
                        durationUs = 3_000_000L,
                        accentColorArgb = 0xFFFFC400L,
                        baseTransform = NativeEngine.Transform2D(posX = 0f, posY = 0.62f, scaleX = 1f, scaleY = 1f),
                        textStyle = TextOverlayStyleState(
                            text = "SIMPULCUT • 60FPS NLE",
                            fontSizeSp = 26f,
                            textColorArgb = 0xFFFFE066L,
                            backgroundColorArgb = 0xB309090DL,
                            bold = true,
                            animIn = OverlayAnimationOption.POP_BOUNCE,
                            animOut = OverlayAnimationOption.FADE_IN
                        )
                    ),
                    TimelineClip(
                        id = 105L,
                        trackId = 2L,
                        trackKind = TrackKind.TEXT,
                        label = "RUST + MEDIA3 ENGINE",
                        timelineStartUs = 3_700_000L,
                        durationUs = 3_100_000L,
                        accentColorArgb = 0xFFFF8F00L,
                        baseTransform = NativeEngine.Transform2D(posX = 0f, posY = 0.62f, scaleX = 1f, scaleY = 1f),
                        textStyle = TextOverlayStyleState(
                            text = "RUST + MEDIA3 ENGINE",
                            fontSizeSp = 24f,
                            textColorArgb = 0xFF00E5FFL,
                            backgroundColorArgb = 0xB313131CL,
                            bold = true,
                            animIn = OverlayAnimationOption.SLIDE_UP,
                            animOut = OverlayAnimationOption.FADE_IN
                        )
                    )
                )
            )

            val audioTrack = TimelineTrack(
                id = 3L,
                name = "Audio & BGM",
                kind = TrackKind.AUDIO,
                clips = listOf(
                    TimelineClip(
                        id = 106L,
                        trackId = 3L,
                        trackKind = TrackKind.AUDIO,
                        label = "Synthwave Pulse BGM (128 BPM)",
                        sourceUri = "simpulcut://bgm/synthwave_pulse",
                        timelineStartUs = 0L,
                        durationUs = 10_000_000L,
                        accentColorArgb = 0xFF00E676L,
                        audioState = AudioClipState(
                            volume = 0.92f,
                            muted = false,
                            fadeInUs = 600_000L,
                            fadeOutUs = 1_200_000L,
                            fadeCurveMode = NativeEngine.FADE_EQUAL_POWER,
                            speed = 1.0f
                        )
                    )
                )
            )

            val stickerTrack = TimelineTrack(
                id = 4L,
                name = "Stickers & FX",
                kind = TrackKind.STICKER,
                clips = listOf(
                    TimelineClip(
                        id = 107L,
                        trackId = 4L,
                        trackKind = TrackKind.STICKER,
                        label = "Fire Badge",
                        timelineStartUs = 1_200_000L,
                        durationUs = 2_200_000L,
                        accentColorArgb = 0xFFAA00FFL,
                        baseTransform = NativeEngine.Transform2D(posX = 0.34f, posY = -0.36f, scaleX = 1.1f, scaleY = 1.1f),
                        stickerGlyph = "🔥"
                    )
                )
            )

            return ProjectDraft(
                projectId = projectId,
                title = title,
                aspectRatio = AspectRatioOption.VERTICAL_9_16,
                playheadUs = 1_500_000L,
                tracks = listOf(videoTrack, textTrack, audioTrack, stickerTrack),
                nextId = 250L
            )
        }

        private fun transformToJson(t: NativeEngine.Transform2D): JSONObject = JSONObject().apply {
            put("pos_x", t.posX.toDouble())
            put("pos_y", t.posY.toDouble())
            put("scale_x", t.scaleX.toDouble())
            put("scale_y", t.scaleY.toDouble())
            put("rotation_deg", t.rotationDeg.toDouble())
            put("opacity", t.opacity.toDouble())
        }

        private fun parseTransform(obj: JSONObject?): NativeEngine.Transform2D {
            if (obj == null) return NativeEngine.Transform2D()
            return NativeEngine.Transform2D(
                posX = obj.optDouble("pos_x", 0.0).toFloat(),
                posY = obj.optDouble("pos_y", 0.0).toFloat(),
                scaleX = obj.optDouble("scale_x", 1.0).toFloat(),
                scaleY = obj.optDouble("scale_y", 1.0).toFloat(),
                rotationDeg = obj.optDouble("rotation_deg", 0.0).toFloat(),
                opacity = obj.optDouble("opacity", 1.0).toFloat()
            )
        }

        fun fromJsonString(json: String): ProjectDraft {
            val root = JSONObject(json)
            val expObj = root.optJSONObject("export_settings")
            val exportConfig = if (expObj != null) {
                ExportConfig(
                    resolutionShortEdge = expObj.optInt("resolution_p", 1080),
                    fps = expObj.optInt("fps", 30),
                    bitrateMbps = expObj.optInt("bitrate_mbps", 16),
                    useHevc = expObj.optBoolean("use_hevc", false)
                )
            } else {
                ExportConfig()
            }

            val tracksList = mutableListOf<TimelineTrack>()
            val tracksArr = root.optJSONArray("tracks")
            if (tracksArr != null) {
                for (i in 0 until tracksArr.length()) {
                    val tObj = tracksArr.getJSONObject(i)
                    val trackId = tObj.optLong("id", (i + 1).toLong())
                    val trackKind = TrackKind.fromJsonKey(tObj.optString("kind", "video"))
                    val clipsList = mutableListOf<TimelineClip>()
                    val clipsArr = tObj.optJSONArray("clips")
                    if (clipsArr != null) {
                        for (j in 0 until clipsArr.length()) {
                            val cObj = clipsArr.getJSONObject(j)
                            val dur = cObj.optLong("duration_us", 3_000_000L)
                            val colorObj = cObj.optJSONObject("color")
                            val audioObj = cObj.optJSONObject("audio")
                            val textObj = cObj.optJSONObject("text_style")
                            val kfArr = cObj.optJSONArray("keyframes")
                            val kfs = mutableListOf<ClipKeyframe>()
                            if (kfArr != null) {
                                for (k in 0 until kfArr.length()) {
                                    val kObj = kfArr.getJSONObject(k)
                                    kfs.add(
                                        ClipKeyframe(
                                            timeUs = kObj.optLong("time_us", 0L),
                                            easingMode = kObj.optInt("easing_mode", NativeEngine.EASING_EASE_IN_OUT),
                                            transform = parseTransform(kObj.optJSONObject("transform"))
                                        )
                                    )
                                }
                            }
                            clipsList.add(
                                TimelineClip(
                                    id = cObj.optLong("id", 100L + j),
                                    trackId = trackId,
                                    trackKind = TrackKind.fromJsonKey(cObj.optString("track_kind", trackKind.jsonKey)),
                                    label = cObj.optString("label", "Clip"),
                                    sourceUri = cObj.optString("source_uri", ""),
                                    timelineStartUs = cObj.optLong("timeline_start_us", 0L),
                                    durationUs = dur,
                                    sourceInUs = cObj.optLong("source_in_us", 0L),
                                    sourceOutUs = cObj.optLong("source_out_us", dur),
                                    reversed = cObj.optBoolean("reversed", false),
                                    accentColorArgb = cObj.optLong("accent_color_argb", 0xFF00E5FFL),
                                    baseTransform = parseTransform(cObj.optJSONObject("base_transform")),
                                    keyframes = kfs,
                                    colorGrade = if (colorObj != null) {
                                        ColorGradeState(
                                            brightness = colorObj.optDouble("brightness", 0.0).toFloat(),
                                            contrast = colorObj.optDouble("contrast", 0.0).toFloat(),
                                            saturation = colorObj.optDouble("saturation", 0.0).toFloat(),
                                            exposure = colorObj.optDouble("exposure", 0.0).toFloat(),
                                            temperature = colorObj.optDouble("temperature", 0.0).toFloat(),
                                            tint = colorObj.optDouble("tint", 0.0).toFloat(),
                                            sharpen = colorObj.optDouble("sharpen", 0.0).toFloat(),
                                            highlights = colorObj.optDouble("highlights", 0.0).toFloat(),
                                            shadows = colorObj.optDouble("shadows", 0.0).toFloat(),
                                            brilliance = colorObj.optDouble("brilliance", 0.0).toFloat(),
                                            fade = colorObj.optDouble("fade", 0.0).toFloat(),
                                            vignette = colorObj.optDouble("vignette", 0.0).toFloat(),
                                            grain = colorObj.optDouble("grain", 0.0).toFloat(),
                                            hslHueShift = colorObj.optDouble("hsl_hue_shift", 0.0).toFloat(),
                                            presetCode = colorObj.optInt("preset_code", 0),
                                            presetIntensity = colorObj.optDouble("preset_intensity", 0.85).toFloat()
                                        )
                                    } else ColorGradeState(),
                                    audioState = if (audioObj != null) {
                                        AudioClipState(
                                            volume = audioObj.optDouble("volume", 1.0).toFloat(),
                                            muted = audioObj.optBoolean("muted", false),
                                            fadeInUs = audioObj.optLong("fade_in_us", 0L),
                                            fadeOutUs = audioObj.optLong("fade_out_us", 0L),
                                            fadeCurveMode = audioObj.optInt("fade_curve_mode", NativeEngine.FADE_EQUAL_POWER),
                                            speed = audioObj.optDouble("speed", 1.0).toFloat(),
                                            pitchSemitones = audioObj.optDouble("pitch_semitones", 0.0).toFloat()
                                        )
                                    } else AudioClipState(),
                                    transitionIn = TransitionOption.fromJsonKey(cObj.optString("transition_in", "none")),
                                    transitionDurationUs = cObj.optLong("transition_duration_us", 350_000L),
                                    textStyle = if (textObj != null) {
                                        TextOverlayStyleState(
                                            text = textObj.optString("text", cObj.optString("label", "Caption")),
                                            fontSizeSp = textObj.optDouble("font_size_sp", 26.0).toFloat(),
                                            textColorArgb = textObj.optLong("text_color_argb", 0xFFFFFFFFL),
                                            backgroundColorArgb = textObj.optLong("background_color_argb", 0x99000000L),
                                            bold = textObj.optBoolean("bold", true),
                                            italic = textObj.optBoolean("italic", false),
                                            animIn = OverlayAnimationOption.fromJsonKey(textObj.optString("anim_in", "pop_bounce")),
                                            animOut = OverlayAnimationOption.fromJsonKey(textObj.optString("anim_out", "fade_in")),
                                            animDurationUs = textObj.optLong("anim_duration_us", 300_000L)
                                        )
                                    } else TextOverlayStyleState(),
                                    stickerGlyph = cObj.optString("sticker_glyph", "✨")
                                )
                            )
                        }
                    }
                    tracksList.add(
                        TimelineTrack(
                            id = trackId,
                            name = tObj.optString("name", trackKind.displayName),
                            kind = trackKind,
                            muted = tObj.optBoolean("muted", false),
                            locked = tObj.optBoolean("locked", false),
                            hidden = tObj.optBoolean("hidden", false),
                            clips = clipsList.sortedBy { it.timelineStartUs }
                        )
                    )
                }
            }

            return ProjectDraft(
                version = root.optInt("version", 1),
                projectId = root.optString("project_id", "simpulcut-draft"),
                title = root.optString("title", "SimpulCut Project"),
                updatedAtEpochMs = root.optLong("updated_at_epoch_ms", System.currentTimeMillis()),
                aspectRatio = AspectRatioOption.fromJsonKey(root.optString("aspect_ratio", "Vertical9x16")),
                playheadUs = root.optLong("playhead_us", 0L),
                magneticSnapEnabled = root.optBoolean("magnetic_snap_enabled", true),
                rippleEditEnabled = root.optBoolean("ripple_edit_enabled", true),
                snapThresholdUs = root.optLong("snap_threshold_us", 120_000L),
                exportConfig = exportConfig,
                tracks = if (tracksList.isNotEmpty()) tracksList else defaultTracks(),
                nextId = root.optLong("next_id", 300L)
            )
        }
    }
}

/**
 * Formats microsecond timestamps into `MM:SS.d` or `MM:SS:FF` NLE timecode.
 */
object TimecodeFormatter {
    fun formatUs(timeUs: Long, includeFrames: Boolean = false, fps: Int = 30): String {
        val clamped = max(0L, timeUs)
        val totalSeconds = clamped / 1_000_000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return if (includeFrames) {
            val remUs = clamped % 1_000_000L
            val frame = ((remUs * max(1, fps)) / 1_000_000L).coerceIn(0L, (fps - 1).toLong())
            String.format("%02d:%02d:%02d", minutes, seconds, frame)
        } else {
            val tenths = (clamped % 1_000_000L) / 100_000L
            String.format("%02d:%02d.%d", minutes, seconds, tenths)
        }
    }
}
