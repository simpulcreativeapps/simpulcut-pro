package io.github.artcraftandroid.capcraft.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FriendlyErrorTest {
    private val fallback = "Couldn't draw a background on this phone. Try again or pick a colour."

    @Test
    fun runtimeTextNeverReachesPeople() {
        val raw = "unet_fp16.onnx: Failed to find kernel for com.microsoft.Gelu(1) (node:'Gelu' ep:'CPUExecutionProvider')."
        assertEquals(fallback, FriendlyError.forUser(raw, fallback))
        assertEquals(fallback, FriendlyError.forUser("model: thread 'x' panicked at src/lib.rs:3", fallback))
        assertEquals(fallback, FriendlyError.forUser("/data/user/0/app/files/x is missing", fallback))
        assertEquals(fallback, FriendlyError.forUser("", fallback))
    }

    @Test
    fun plainSentencesStay() {
        assertEquals("The footage is too short to cut.", FriendlyError.forUser("The footage is too short to cut.", fallback))
        assertEquals("No internet connection.", FriendlyError.forUser("No internet connection.", fallback))
    }

    @Test
    fun aCancelSaysNothing() {
        assertNull(FriendlyError.forUser("cancelled", fallback))
        assertEquals(fallback, friendly("cancelled", fallback))
    }
}
