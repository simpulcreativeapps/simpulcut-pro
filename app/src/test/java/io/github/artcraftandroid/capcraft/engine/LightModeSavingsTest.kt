package io.github.artcraftandroid.capcraft.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LightModeSavingsTest {
    private fun inputs(
        ramMb: Float = 7_400f,
        models: Float = 0f,
        ai: Boolean = false,
        strips: Float = 0f,
        tiles: Float = 0f,
        log: Int = 64,
    ) = LightModeSavings.Inputs(ramMb, models, ai, strips, tiles, log)

    private fun part(e: LightModeSavings.Estimate, label: String) = e.parts.firstOrNull { it.label == label }?.mb ?: 0f

    @Test
    fun frameCacheFollowsTheEngineBudget() {
        // 7.4 GB phone: 7400 / 32 = 231 MB off, 128 MB light
        assertEquals(231.25f - 128f, part(LightModeSavings.estimate(inputs()), "Preview frame cache"), 0.01f)
        // a 4 GB phone is at the 128 MB floor either way: nothing saved there
        assertEquals(0f, part(LightModeSavings.estimate(inputs(ramMb = 4_000f)), "Preview frame cache"), 0.01f)
        // 16 GB is capped at 512 MB
        assertEquals(384f, part(LightModeSavings.estimate(inputs(ramMb = 16_384f)), "Preview frame cache"), 0.01f)
    }

    @Test
    fun cachesCountOnlyWhatIsAboveTheLightCap() {
        val e = LightModeSavings.estimate(inputs(strips = 50f, tiles = 8f))
        assertEquals(26f, part(e, "Timeline pictures"), 0.01f)
        assertEquals(0f, part(e, "Picker thumbnails"), 0.01f)
        // never more than the normal cap allows
        assertEquals(40f, part(LightModeSavings.estimate(inputs(strips = 500f)), "Timeline pictures"), 0.01f)
    }

    @Test
    fun threadsOnlyWhileAnAiJobRuns() {
        assertEquals(0f, part(LightModeSavings.estimate(inputs(ai = false)), "AI threads"), 0.01f)
        assertEquals(16f, part(LightModeSavings.estimate(inputs(ai = true)), "AI threads"), 0.01f)
    }

    @Test
    fun keptModelsAreCappedAndTheTotalAddsUp() {
        val e = LightModeSavings.estimate(inputs(models = 9_000f, log = 3_000))
        assertEquals(LightModeSavings.MODELS_CAP_MB, part(e, "AI models kept warm"), 0.01f)
        assertTrue(part(e, "Diagnostic log") > 0.4f)
        assertEquals(e.parts.sumOf { it.mb.toDouble() }.toFloat(), e.totalMb, 0.01f)
    }

    @Test
    fun zeroPartsAreLeftOut() {
        val e = LightModeSavings.estimate(inputs(ramMb = 4_000f))
        assertTrue(e.parts.isEmpty())
        assertEquals(0f, e.totalMb, 0.001f)
    }

    @Test
    fun aModelNotedTwiceCountsOnce() {
        LightModeSavings.noteModel("test-model", 350f)
        LightModeSavings.noteModel("test-model", 350f)
        assertTrue(LightModeSavings.keptModelsMb() >= 350f && LightModeSavings.keptModelsMb() < 700f)
    }
}
