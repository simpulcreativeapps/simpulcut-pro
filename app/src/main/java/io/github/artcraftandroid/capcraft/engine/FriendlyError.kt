package io.github.artcraftandroid.capcraft.engine

/**
 * What a tool says when it fails: the engine's own words when they are already a plain sentence
 * for people ("The footage is too short to cut."), otherwise the tool's [fallback] — never the
 * runtime's text (ONNX kernels, file paths, panics). The detail goes to the log either way.
 */
object FriendlyError {
    private val TECHNICAL = listOf(
        ".onnx", "kernel", "executionprovider", "onnx runtime", "onnxruntime", "model:", "tensor",
        "panicked", "panic", "::", "exception", "error:", "jni", "ffmpeg", "status=", "0x", "/data/",
        "/storage/", "failed to", "unwrap", "null", "errno", "sigabrt", "float16", "op with name", "node:",
        "decoder failed", "mediacodec", "sha256", "http", "rust", ".rs:", "stack",
    )

    /** At most this many characters read as a sentence meant for people. */
    private const val MAX_PLAIN = 140

    /** Whether [raw] can be shown as it is. */
    fun isPlain(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_PLAIN || '\n' in text) return false
        val lower = text.lowercase()
        if (TECHNICAL.any { it in lower }) return false
        // a sentence: starts with a capital letter and ends like one
        return text.first().isUpperCase() && text.last() in ".!?)"
    }

    /** [raw] as something to show, or null when it was only a cancel. */
    fun forUser(raw: String?, fallback: String, tag: String = "tool"): String? {
        val text = raw?.trim().orEmpty()
        if (text.contains("cancel", ignoreCase = true)) return null
        if (isPlain(text)) return text
        if (text.isNotEmpty()) runCatching { android.util.Log.w("capcraft", "$tag failed: $text") }
        return fallback
    }
}

/** [FriendlyError.forUser], never null (a cancel reads as the fallback too, for places that already skip cancels). */
fun friendly(raw: String?, fallback: String, tag: String = "tool"): String =
    FriendlyError.forUser(raw, fallback, tag) ?: fallback
