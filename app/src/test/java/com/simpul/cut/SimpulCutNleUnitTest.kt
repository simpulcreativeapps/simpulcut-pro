package com.simpul.cut

import com.simpul.cut.engine.NativeEngine
import com.simpul.cut.model.AspectRatioOption
import com.simpul.cut.model.ProjectDraft
import com.simpul.cut.model.TimecodeFormatter
import com.simpul.cut.model.TrackKind
import io.github.artcraftandroid.capcraft.core.SimpulSyncReport
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.SimpulStudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & Integration Tests for **SimpulCut Pro** (`com.simpul.cut`), built on **CapCraft for Android (0.0.4-beta)**,
 * **Concat Engine**, and **SimpulSync Engine v4.1** under **AGPL-3.0-or-later**.
 */
class SimpulCutNleUnitTest {

    @Test
    fun testNativeEngineColorMatrixAndEasingFallback() {
        val version = NativeEngine.getEngineVersion()
        assertTrue(version.contains("simpulcut"))
        assertTrue(version.contains("simpulsync"))

        val matrix = NativeEngine.computeColorMatrix(
            brightness = 0.1f,
            contrast = 0.2f,
            saturation = 0.15f,
            exposure = 0.0f,
            temperature = 0.1f,
            tint = 0.0f,
            presetCode = NativeEngine.PRESET_CINEMATIC_TEAL_ORANGE,
            presetIntensity = 0.8f
        )
        assertEquals(20, matrix.size)
        assertTrue(matrix[0] > 0.5f)
        assertEquals(1.0f, matrix[18], 1e-5f)

        val easeMid = NativeEngine.evaluateEasing(NativeEngine.EASING_EASE_IN_OUT, 0.5f)
        assertEquals(0.5f, easeMid, 0.05f)

        val springEnd = NativeEngine.evaluateEasing(NativeEngine.EASING_SPRING, 1.0f)
        assertEquals(1.0f, springEnd, 1e-4f)

        val peaks = NativeEngine.synthesizeWaveformPeaks(0xCAFEBABEL, 32)
        assertEquals(32, peaks.size)
        assertTrue(peaks.all { it in 0.05f..1.0f })

        val gain = NativeEngine.computeAudioEnvelopeGain(
            volume = 1.0f,
            muted = false,
            fadeInUs = 500_000L,
            fadeOutUs = 500_000L,
            fadeCurveMode = NativeEngine.FADE_S_CURVE,
            localTimeUs = 250_000L,
            clipDurationUs = 2_000_000L
        )
        assertEquals(0.5f, gain, 0.05f)

        val snapped = NativeEngine.computeMagneticSnap(
            candidateUs = 1_960_000L,
            thresholdUs = 100_000L,
            anchorsUs = longArrayOf(0L, 1_000_000L, 2_000_000L)
        )
        assertEquals(2_000_000L, snapped)
    }

    @Test
    fun testDemoProjectAndKeyframeTransformEvaluation() {
        val demo = ProjectDraft.createDemoProject()
        assertEquals(4, demo.tracks.size)
        assertEquals(10_000_000L, demo.totalDurationUs)
        assertEquals(Pair(1080, 1920), AspectRatioOption.VERTICAL_9_16.dimensionsForShortEdge(1080))
        assertEquals("00:03.5", TimecodeFormatter.formatUs(3_500_000L))

        val firstVideoClip = demo.tracks.first { it.kind == TrackKind.VIDEO }.clips.first()
        val tfStart = firstVideoClip.evaluateTransformAt(0L)
        val tfEnd = firstVideoClip.evaluateTransformAt(3_500_000L)
        assertEquals(1.0f, tfStart.scaleX, 1e-3f)
        assertEquals(1.16f, tfEnd.scaleX, 1e-3f)
    }

    @Test
    fun testFourThemeDesignSystemAndSimpulSyncReport() {
        val themes = SimpulStudioTheme.entries
        assertEquals(4, themes.size)
        assertEquals("Light", SimpulStudioTheme.LIGHT.label)
        assertFalse(SimpulStudioTheme.LIGHT.isDark)
        assertEquals("Dark", SimpulStudioTheme.DARK.label)
        assertTrue(SimpulStudioTheme.DARK.isDark)
        assertEquals("Expressive", SimpulStudioTheme.EXPRESSIVE.label)
        assertFalse(SimpulStudioTheme.EXPRESSIVE.isDark)
        assertEquals("Liquid Glass", SimpulStudioTheme.LIQUID_GLASS.label)
        assertTrue(SimpulStudioTheme.LIQUID_GLASS.isDark)

        ActiveStudioThemeState.value = SimpulStudioTheme.LIQUID_GLASS
        assertEquals(SimpulStudioTheme.LIQUID_GLASS, ActiveStudioThemeState.value)
        ActiveStudioThemeState.value = SimpulStudioTheme.LIGHT
        assertEquals(SimpulStudioTheme.LIGHT, ActiveStudioThemeState.value)

        val report = SimpulSyncReport(
            offsetUs = 12_500L,
            confidencePercent = 98.8,
            jitterMs = 0.3,
            alignedClips = 3u,
            beatMarkersUs = listOf(500_000L, 1_000_000L, 1_500_000L),
            summary = "SimpulSync v4.1 AutoSync • 98.8% Acoustic Match • 3 Tracks Aligned (±0.3ms)"
        )
        assertEquals(12_500L, report.offsetUs)
        assertEquals(98.8, report.confidencePercent, 1e-3)
        assertEquals(3u, report.alignedClips)
        assertEquals(3, report.beatMarkersUs.size)
        assertTrue(report.summary.contains("SimpulSync v4.1"))
    }
}
