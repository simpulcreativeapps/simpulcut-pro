package com.simpul.cut.xml

import com.simpul.cut.model.AspectRatioOption
import com.simpul.cut.model.AudioClipState
import com.simpul.cut.model.ColorGradeState
import com.simpul.cut.model.ExportConfig
import com.simpul.cut.model.ProjectDraft
import com.simpul.cut.model.TextOverlayStyleState
import com.simpul.cut.model.TimelineClip
import com.simpul.cut.model.TimelineTrack
import com.simpul.cut.model.TrackKind
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.roundToLong
import org.w3c.dom.Element
import org.w3c.dom.NodeList
import org.xml.sax.InputSource
import java.io.StringReader

/**
 * Clean-Room **Adobe Premiere Pro / Final Cut Pro 7 (`<xmeml version="4">`)** XML Timeline
 * Serializer & Parser for **SimpulCut Pro** (MIT License).
 *
 * Allows creators to:
 * 1. Export any `.simpulcut` multi-track timeline as a standard `.xml` (`<xmeml version="4">`) file
 *    that opens directly in Adobe Premiere Pro, DaVinci Resolve, Final Cut Pro, Kdenlive, or Olive.
 * 2. Import/Open any Premiere Pro `.xml` (`<xmeml>`) sequence back into **SimpulCut Pro** with
 *    frame-accurate `<start>`, `<end>`, `<in>`, `<out>`, `<pathurl>`, timebase FPS, speed/reverse,
 *    and color grading parameters preserved.
 */
object PremiereXmlCodec {

    fun toPremiereXml(draft: ProjectDraft): String {
        val fps = draft.exportConfig.fps.coerceIn(24, 60)
        val (width, height) = draft.aspectRatio.dimensionsForShortEdge(draft.exportConfig.resolutionShortEdge)
        val totalFrames = max(1L, usToFrames(draft.totalDurationUs, fps))

        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<!DOCTYPE xmeml>\n")
        sb.append("<xmeml version=\"4\">\n")
        sb.append("  <project>\n")
        sb.append("    <name>${escapeXml(draft.title)}</name>\n")
        sb.append("    <children>\n")
        sb.append("      <sequence id=\"${escapeXml(draft.projectId)}\">\n")
        sb.append("        <name>${escapeXml(draft.title)}</name>\n")
        sb.append("        <duration>$totalFrames</duration>\n")
        sb.append("        <rate>\n")
        sb.append("          <timebase>$fps</timebase>\n")
        sb.append("          <ntsc>FALSE</ntsc>\n")
        sb.append("        </rate>\n")
        sb.append("        <timecode>\n")
        sb.append("          <rate>\n")
        sb.append("            <timebase>$fps</timebase>\n")
        sb.append("            <ntsc>FALSE</ntsc>\n")
        sb.append("          </rate>\n")
        sb.append("          <string>00:00:00:00</string>\n")
        sb.append("          <frame>0</frame>\n")
        sb.append("          <displayformat>NDF</displayformat>\n")
        sb.append("        </timecode>\n")
        sb.append("        <media>\n")

        // 1. VIDEO & TITLE TRACKS
        sb.append("          <video>\n")
        sb.append("            <format>\n")
        sb.append("              <samplecharacteristics>\n")
        sb.append("                <rate>\n")
        sb.append("                  <timebase>$fps</timebase>\n")
        sb.append("                  <ntsc>FALSE</ntsc>\n")
        sb.append("                </rate>\n")
        sb.append("                <width>$width</width>\n")
        sb.append("                <height>$height</height>\n")
        sb.append("                <anamorphic>FALSE</anamorphic>\n")
        sb.append("                <pixelaspectratio>square</pixelaspectratio>\n")
        sb.append("                <fielddominance>none</fielddominance>\n")
        sb.append("              </samplecharacteristics>\n")
        sb.append("            </format>\n")

        val videoAndTextTracks = draft.tracks.filter {
            it.kind == TrackKind.VIDEO || it.kind == TrackKind.TEXT
        }
        videoAndTextTracks.forEach { track ->
            sb.append("            <track>\n")
            sb.append("              <enabled>${if (track.hidden) "FALSE" else "TRUE"}</enabled>\n")
            sb.append("              <locked>${if (track.locked) "TRUE" else "FALSE"}</locked>\n")
            track.clips.forEach { clip ->
                val startFrame = usToFrames(clip.timelineStartUs, fps)
                val endFrame = max(startFrame + 1L, usToFrames(clip.timelineEndUs, fps))
                val inFrame = usToFrames(clip.sourceInUs, fps)
                val outFrame = max(inFrame + 1L, usToFrames(clip.sourceOutUs, fps))
                val durFrames = max(1L, endFrame - startFrame)
                val uri = clip.sourceUri.ifBlank {
                    if (clip.trackKind == TrackKind.TEXT) "simpulcut://text/${clip.id}"
                    else "simpulcut://procedural/neon_skyline"
                }

                sb.append("              <clipitem id=\"clipitem-${clip.id}\">\n")
                sb.append("                <name>${escapeXml(clip.label)}</name>\n")
                sb.append("                <enabled>TRUE</enabled>\n")
                sb.append("                <duration>$durFrames</duration>\n")
                sb.append("                <rate>\n")
                sb.append("                  <timebase>$fps</timebase>\n")
                sb.append("                  <ntsc>FALSE</ntsc>\n")
                sb.append("                </rate>\n")
                sb.append("                <start>$startFrame</start>\n")
                sb.append("                <end>$endFrame</end>\n")
                sb.append("                <in>$inFrame</in>\n")
                sb.append("                <out>$outFrame</out>\n")
                sb.append("                <file id=\"file-${clip.id}\">\n")
                sb.append("                  <name>${escapeXml(clip.label)}</name>\n")
                sb.append("                  <pathurl>${escapeXml(uri)}</pathurl>\n")
                sb.append("                  <rate>\n")
                sb.append("                    <timebase>$fps</timebase>\n")
                sb.append("                    <ntsc>FALSE</ntsc>\n")
                sb.append("                  </rate>\n")
                sb.append("                  <duration>${max(outFrame, durFrames)}</duration>\n")
                sb.append("                </file>\n")

                // Speed / Reverse Time Remap Filter
                if (clip.audioState.speed != 1.0f || clip.reversed) {
                    sb.append("                <filter>\n")
                    sb.append("                  <effect>\n")
                    sb.append("                    <name>Time Remap</name>\n")
                    sb.append("                    <effectid>timeremap</effectid>\n")
                    sb.append("                    <effectcategory>motion</effectcategory>\n")
                    sb.append("                    <effecttype>motion</effecttype>\n")
                    sb.append("                    <mediatype>video</mediatype>\n")
                    sb.append("                    <parameter>\n")
                    sb.append("                      <parameterid>speed</parameterid>\n")
                    sb.append("                      <name>speed</name>\n")
                    sb.append("                      <value>${clip.audioState.speed * 100f}</value>\n")
                    sb.append("                    </parameter>\n")
                    sb.append("                    <parameter>\n")
                    sb.append("                      <parameterid>reverse</parameterid>\n")
                    sb.append("                      <name>reverse</name>\n")
                    sb.append("                      <value>${if (clip.reversed) "TRUE" else "FALSE"}</value>\n")
                    sb.append("                    </parameter>\n")
                    sb.append("                  </effect>\n")
                    sb.append("                </filter>\n")
                }

                // SimpulCut Color Grading & Sharpen Filter Metadata
                val cg = clip.colorGrade
                sb.append("                <filter>\n")
                sb.append("                  <effect>\n")
                sb.append("                    <name>SimpulCut Color Grade</name>\n")
                sb.append("                    <effectid>simpulcut_color</effectid>\n")
                sb.append("                    <mediatype>video</mediatype>\n")
                appendParam(sb, "track_kind", clip.trackKind.jsonKey)
                appendParam(sb, "brightness", cg.brightness.toString())
                appendParam(sb, "contrast", cg.contrast.toString())
                appendParam(sb, "saturation", cg.saturation.toString())
                appendParam(sb, "exposure", cg.exposure.toString())
                appendParam(sb, "temperature", cg.temperature.toString())
                appendParam(sb, "tint", cg.tint.toString())
                appendParam(sb, "sharpen", cg.sharpen.toString())
                appendParam(sb, "highlights", cg.highlights.toString())
                appendParam(sb, "shadows", cg.shadows.toString())
                appendParam(sb, "brilliance", cg.brilliance.toString())
                appendParam(sb, "fade", cg.fade.toString())
                appendParam(sb, "vignette", cg.vignette.toString())
                appendParam(sb, "grain", cg.grain.toString())
                appendParam(sb, "preset_code", cg.presetCode.toString())
                if (clip.trackKind == TrackKind.TEXT) {
                    appendParam(sb, "caption_text", clip.textStyle.text)
                }
                sb.append("                  </effect>\n")
                sb.append("                </filter>\n")
                sb.append("              </clipitem>\n")
            }
            sb.append("            </track>\n")
        }
        sb.append("          </video>\n")

        // 2. AUDIO TRACKS
        sb.append("          <audio>\n")
        sb.append("            <format>\n")
        sb.append("              <samplecharacteristics>\n")
        sb.append("                <depth>16</depth>\n")
        sb.append("                <samplerate>48000</samplerate>\n")
        sb.append("              </samplecharacteristics>\n")
        sb.append("            </format>\n")

        draft.tracks.filter { it.kind == TrackKind.AUDIO }.forEach { track ->
            sb.append("            <track>\n")
            sb.append("              <enabled>${if (track.muted) "FALSE" else "TRUE"}</enabled>\n")
            sb.append("              <locked>${if (track.locked) "TRUE" else "FALSE"}</locked>\n")
            track.clips.forEach { clip ->
                val startFrame = usToFrames(clip.timelineStartUs, fps)
                val endFrame = max(startFrame + 1L, usToFrames(clip.timelineEndUs, fps))
                val inFrame = usToFrames(clip.sourceInUs, fps)
                val outFrame = max(inFrame + 1L, usToFrames(clip.sourceOutUs, fps))
                val durFrames = max(1L, endFrame - startFrame)
                val uri = clip.sourceUri.ifBlank { "simpulcut://bgm/synthwave_pulse" }

                sb.append("              <clipitem id=\"audioclip-${clip.id}\">\n")
                sb.append("                <name>${escapeXml(clip.label)}</name>\n")
                sb.append("                <enabled>${if (clip.audioState.muted) "FALSE" else "TRUE"}</enabled>\n")
                sb.append("                <duration>$durFrames</duration>\n")
                sb.append("                <rate>\n")
                sb.append("                  <timebase>$fps</timebase>\n")
                sb.append("                  <ntsc>FALSE</ntsc>\n")
                sb.append("                </rate>\n")
                sb.append("                <start>$startFrame</start>\n")
                sb.append("                <end>$endFrame</end>\n")
                sb.append("                <in>$inFrame</in>\n")
                sb.append("                <out>$outFrame</out>\n")
                sb.append("                <file id=\"audiofile-${clip.id}\">\n")
                sb.append("                  <name>${escapeXml(clip.label)}</name>\n")
                sb.append("                  <pathurl>${escapeXml(uri)}</pathurl>\n")
                sb.append("                </file>\n")
                sb.append("                <filter>\n")
                sb.append("                  <effect>\n")
                sb.append("                    <name>Audio Levels</name>\n")
                sb.append("                    <effectid>audiolevels</effectid>\n")
                sb.append("                    <mediatype>audio</mediatype>\n")
                appendParam(sb, "level", clip.audioState.volume.toString())
                appendParam(sb, "fade_in_us", clip.audioState.fadeInUs.toString())
                appendParam(sb, "fade_out_us", clip.audioState.fadeOutUs.toString())
                sb.append("                  </effect>\n")
                sb.append("                </filter>\n")
                sb.append("              </clipitem>\n")
            }
            sb.append("            </track>\n")
        }
        sb.append("          </audio>\n")

        sb.append("        </media>\n")
        sb.append("      </sequence>\n")
        sb.append("    </children>\n")
        sb.append("  </project>\n")
        sb.append("</xmeml>\n")
        return sb.toString()
    }

    /**
     * Parses an Adobe Premiere Pro / Final Cut Pro 7 `<xmeml>` XML string back into a live
     * editable [ProjectDraft].
     */
    fun fromPremiereXml(xmlContent: String): ProjectDraft {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            try {
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            } catch (_: Throwable) {}
        }
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(InputSource(StringReader(xmlContent.trim())))
        val root = doc.documentElement

        val seqElem = firstElementByTag(root, "sequence") ?: root
        val seqId = seqElem.getAttribute("id").ifBlank { "simpulcut-xml-${System.currentTimeMillis()}" }
        val seqName = directChildText(seqElem, "name")
            ?: firstElementByTag(root, "name")?.textContent?.trim()
            ?: "Imported Premiere XML Project"

        val rateElem = firstElementByTag(seqElem, "rate")
        val fps = (rateElem?.let { directChildText(it, "timebase")?.toIntOrNull() } ?: 30).coerceIn(12, 120)

        val videoElem = firstElementByTag(seqElem, "video")
        val width = videoElem?.let { firstElementByTag(it, "width")?.textContent?.trim()?.toIntOrNull() } ?: 1080
        val height = videoElem?.let { firstElementByTag(it, "height")?.textContent?.trim()?.toIntOrNull() } ?: 1920
        val aspectRatio = when {
            width > height * 1.2 -> AspectRatioOption.LANDSCAPE_16_9
            kotlin.math.abs(width - height) <= 32 -> AspectRatioOption.SQUARE_1_1
            height.toFloat() / max(1, width).toFloat() in 1.15f..1.35f -> AspectRatioOption.PORTRAIT_4_5
            else -> AspectRatioOption.VERTICAL_9_16
        }
        val shortEdge = minOf(width, height).let { edge ->
            when {
                edge <= 760 -> 720
                edge >= 1800 -> 2160
                else -> 1080
            }
        }

        val videoClips = mutableListOf<TimelineClip>()
        val textClips = mutableListOf<TimelineClip>()
        val audioClips = mutableListOf<TimelineClip>()
        var nextClipId = 101L

        // Pre-index all <file id="..."> definitions for Premiere Pro deduplicated <file id="..."/> references
        val fileUrlIndex = mutableMapOf<String, String>()
        val allFileNodes = root.getElementsByTagName("file")
        for (i in 0 until allFileNodes.length) {
            val fEl = allFileNodes.item(i) as? Element ?: continue
            val fid = fEl.getAttribute("id")
            val purl = directChildText(fEl, "pathurl")
            if (fid.isNotBlank() && !purl.isNullOrBlank()) {
                fileUrlIndex[fid] = purl
            }
        }

        // Parse Video & Text tracks
        if (videoElem != null) {
            val vTracks = childElementsByTag(videoElem, "track")
            vTracks.forEach { trackEl ->
                val clipItems = childElementsByTag(trackEl, "clipitem") + childElementsByTag(trackEl, "generatoritem")
                clipItems.forEach { clipEl ->
                    val clipId = nextClipId++
                    val name = directChildText(clipEl, "name") ?: "Clip $clipId"
                    val clipFps = firstElementByTag(clipEl, "rate")
                        ?.let { directChildText(it, "timebase")?.toIntOrNull() }
                        ?: fps
                    val rawStart = directChildText(clipEl, "start")?.toLongOrNull() ?: 0L
                    val startFrame = if (rawStart < 0L) max(0L, directChildText(clipEl, "in")?.toLongOrNull() ?: 0L) else rawStart
                    val rawEnd = directChildText(clipEl, "end")?.toLongOrNull() ?: (startFrame + clipFps * 3L)
                    val endFrame = if (rawEnd <= startFrame) startFrame + clipFps * 3L else rawEnd
                    val inFrame = directChildText(clipEl, "in")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val outFrame = directChildText(clipEl, "out")?.toLongOrNull() ?: (inFrame + max(1L, endFrame - startFrame))

                    val startUs = framesToUs(startFrame, clipFps)
                    val durUs = max(100_000L, framesToUs(max(1L, endFrame - startFrame), clipFps))
                    val inUs = framesToUs(inFrame, clipFps)
                    val outUs = max(inUs + 100_000L, framesToUs(outFrame, clipFps))

                    val fileEl = firstElementByTag(clipEl, "file")
                    val pathUrl = fileEl?.let {
                        directChildText(it, "pathurl") ?: fileUrlIndex[it.getAttribute("id")]
                    } ?: ""

                    val params = extractFilterParameters(clipEl)
                    val speedPct = params["speed"]?.toFloatOrNull() ?: 100f
                    val speed = (speedPct / 100f).coerceIn(0.2f, 4.0f)
                    val reversed = params["reverse"]?.equals("TRUE", ignoreCase = true) == true
                    val isGeneratorText = clipEl.tagName.equals("generatoritem", ignoreCase = true)
                    val kindKey = params["track_kind"] ?: if (isGeneratorText || pathUrl.startsWith("simpulcut://text/")) "text" else "video"
                    val isText = kindKey.equals("text", ignoreCase = true)

                    val grade = ColorGradeState(
                        brightness = params["brightness"]?.toFloatOrNull() ?: 0f,
                        contrast = params["contrast"]?.toFloatOrNull() ?: 0f,
                        saturation = params["saturation"]?.toFloatOrNull() ?: 0f,
                        exposure = params["exposure"]?.toFloatOrNull() ?: 0f,
                        temperature = params["temperature"]?.toFloatOrNull() ?: 0f,
                        tint = params["tint"]?.toFloatOrNull() ?: 0f,
                        sharpen = params["sharpen"]?.toFloatOrNull() ?: 0f,
                        highlights = params["highlights"]?.toFloatOrNull() ?: 0f,
                        shadows = params["shadows"]?.toFloatOrNull() ?: 0f,
                        brilliance = params["brilliance"]?.toFloatOrNull() ?: 0f,
                        fade = params["fade"]?.toFloatOrNull() ?: 0f,
                        vignette = params["vignette"]?.toFloatOrNull() ?: 0f,
                        grain = params["grain"]?.toFloatOrNull() ?: 0f,
                        presetCode = params["preset_code"]?.toIntOrNull() ?: 0
                    )

                    if (isText) {
                        val captionText = params["caption_text"] ?: name
                        textClips.add(
                            TimelineClip(
                                id = clipId,
                                trackId = 2L,
                                trackKind = TrackKind.TEXT,
                                label = captionText,
                                sourceUri = pathUrl,
                                timelineStartUs = startUs,
                                durationUs = durUs,
                                sourceInUs = inUs,
                                sourceOutUs = outUs,
                                textStyle = TextOverlayStyleState(text = captionText)
                            )
                        )
                    } else {
                        videoClips.add(
                            TimelineClip(
                                id = clipId,
                                trackId = 1L,
                                trackKind = TrackKind.VIDEO,
                                label = name,
                                sourceUri = pathUrl,
                                timelineStartUs = startUs,
                                durationUs = durUs,
                                sourceInUs = inUs,
                                sourceOutUs = outUs,
                                reversed = reversed,
                                colorGrade = grade,
                                audioState = AudioClipState(speed = speed)
                            )
                        )
                    }
                }
            }
        }

        // Parse Audio tracks
        val audioElem = firstElementByTag(seqElem, "audio")
        if (audioElem != null) {
            val aTracks = childElementsByTag(audioElem, "track")
            aTracks.forEach { trackEl ->
                val clipItems = childElementsByTag(trackEl, "clipitem")
                clipItems.forEach { clipEl ->
                    val clipId = nextClipId++
                    val name = directChildText(clipEl, "name") ?: "Audio $clipId"
                    val clipFps = firstElementByTag(clipEl, "rate")
                        ?.let { directChildText(it, "timebase")?.toIntOrNull() }
                        ?: fps
                    val startFrame = directChildText(clipEl, "start")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val endFrame = directChildText(clipEl, "end")?.toLongOrNull() ?: (startFrame + clipFps * 4L)
                    val inFrame = directChildText(clipEl, "in")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val outFrame = directChildText(clipEl, "out")?.toLongOrNull() ?: (inFrame + max(1L, endFrame - startFrame))

                    val startUs = framesToUs(startFrame, clipFps)
                    val durUs = max(100_000L, framesToUs(max(1L, endFrame - startFrame), clipFps))
                    val inUs = framesToUs(inFrame, clipFps)
                    val outUs = max(inUs + 100_000L, framesToUs(outFrame, clipFps))
                    val enabled = directChildText(clipEl, "enabled")?.equals("FALSE", ignoreCase = true) != true

                    val fileEl = firstElementByTag(clipEl, "file")
                    val pathUrl = fileEl?.let {
                        directChildText(it, "pathurl") ?: fileUrlIndex[it.getAttribute("id")]
                    } ?: ""
                    val params = extractFilterParameters(clipEl)
                    val volume = (params["level"]?.toFloatOrNull() ?: 1.0f).coerceIn(0f, 2f)
                    val fadeInUs = params["fade_in_us"]?.toLongOrNull() ?: 0L
                    val fadeOutUs = params["fade_out_us"]?.toLongOrNull() ?: 0L

                    audioClips.add(
                        TimelineClip(
                            id = clipId,
                            trackId = 3L,
                            trackKind = TrackKind.AUDIO,
                            label = name,
                            sourceUri = pathUrl,
                            timelineStartUs = startUs,
                            durationUs = durUs,
                            sourceInUs = inUs,
                            sourceOutUs = outUs,
                            accentColorArgb = 0xFF00E676L,
                            audioState = AudioClipState(
                                volume = volume,
                                muted = !enabled,
                                fadeInUs = fadeInUs,
                                fadeOutUs = fadeOutUs
                            )
                        )
                    )
                }
            }
        }

        val tracks = listOf(
            TimelineTrack(id = 1L, name = "Main Video", kind = TrackKind.VIDEO, clips = videoClips.sortedBy { it.timelineStartUs }),
            TimelineTrack(id = 2L, name = "Text & Captions", kind = TrackKind.TEXT, clips = textClips.sortedBy { it.timelineStartUs }),
            TimelineTrack(id = 3L, name = "Audio & BGM", kind = TrackKind.AUDIO, clips = audioClips.sortedBy { it.timelineStartUs }),
            TimelineTrack(id = 4L, name = "Stickers & FX", kind = TrackKind.STICKER, clips = emptyList())
        )

        return ProjectDraft(
            projectId = seqId,
            title = seqName,
            aspectRatio = aspectRatio,
            exportConfig = ExportConfig(resolutionShortEdge = shortEdge, fps = fps),
            tracks = tracks,
            nextId = nextClipId + 50L
        )
    }

    fun saveXmlFile(directory: File, draft: ProjectDraft): File {
        directory.mkdirs()
        val file = File(directory, "${draft.projectId}.xml")
        file.writeText(toPremiereXml(draft), Charsets.UTF_8)
        return file
    }

    private fun usToFrames(timeUs: Long, fps: Int): Long =
        ((max(0L, timeUs).toDouble() * fps.toDouble()) / 1_000_000.0).roundToLong()

    private fun framesToUs(frames: Long, fps: Int): Long =
        ((max(0L, frames).toDouble() * 1_000_000.0) / max(1, fps).toDouble()).roundToLong()

    private fun appendParam(sb: StringBuilder, id: String, value: String) {
        sb.append("                    <parameter>\n")
        sb.append("                      <parameterid>${escapeXml(id)}</parameterid>\n")
        sb.append("                      <name>${escapeXml(id)}</name>\n")
        sb.append("                      <value>${escapeXml(value)}</value>\n")
        sb.append("                    </parameter>\n")
    }

    private fun escapeXml(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private fun firstElementByTag(parent: Element, tagName: String): Element? {
        val list: NodeList = parent.getElementsByTagName(tagName)
        return if (list.length > 0) list.item(0) as? Element else null
    }

    private fun childElementsByTag(parent: Element, tagName: String): List<Element> {
        val out = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName.equals(tagName, ignoreCase = true)) {
                out.add(node)
            }
        }
        return out
    }

    private fun directChildText(parent: Element, tagName: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.tagName.equals(tagName, ignoreCase = true)) {
                return node.textContent?.trim()
            }
        }
        return null
    }

    private fun extractFilterParameters(clipEl: Element): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val params = clipEl.getElementsByTagName("parameter")
        for (i in 0 until params.length) {
            val pEl = params.item(i) as? Element ?: continue
            val id = directChildText(pEl, "parameterid") ?: continue
            val value = directChildText(pEl, "value") ?: ""
            map[id] = value
        }
        return map
    }
}
