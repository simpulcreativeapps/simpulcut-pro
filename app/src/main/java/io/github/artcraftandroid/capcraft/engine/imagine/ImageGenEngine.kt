package io.github.artcraftandroid.capcraft.engine.imagine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The shape a generated picture is cut to. The model draws a 512 square; the others are its middle. */
enum class ImageGenSize(val label: String, val width: Int, val height: Int) {
    SQUARE("1:1", 512, 512),
    PORTRAIT("9:16", 288, 512),
    LANDSCAPE("16:9", 512, 288),
}

/** What the picture is for once it is on the timeline. */
enum class ImageGenUse(val label: String) {
    STICKER("Sticker"),
    BACKGROUND("Background"),
    OVERLAY("Overlay"),
}

/** A downloadable image model, as the download card shows it. */
data class ImageGenModel(
    val id: String,
    val label: String,
    /** The download's size in bytes. */
    val bytes: Long,
    /** Memory it needs free while it draws, in MB. */
    val ramMb: Long,
    val installed: Boolean,
    val licenseName: String,
    val licenseUrl: String,
    /** The licence's use restrictions in one paragraph: shown before the download, never skipped. */
    val licenseNotice: String,
)

/** Where a generation is, for the progress line. */
enum class ImageGenStage(val label: String) {
    WORDS("Reading the words…"),
    DRAWING("Drawing…"),
    DEVELOPING("Developing the picture…"),
    CHECKING("Checking the picture…"),
}

/**
 * The generator said no: the words asked for something it does not draw, or the finished picture
 * did not pass the check. There is no picture, and [message] is for the person.
 */
class ImageGenRefused(message: String) : Exception(message)

/**
 * The image generator as the UI sees it. The real one is the engine's `concat-imagine` (SDXS on
 * ONNX Runtime, a prompt blocklist before and an NSFW check after); [ImageGen.engine] holds
 * whichever is in use.
 */
interface ImageGenEngine {
    /** The models on offer and whether each is downloaded. */
    suspend fun models(): List<ImageGenModel>

    /** Downloads model [id], reporting 0..1. Returns once every file is in and verified. */
    suspend fun download(id: String, onProgress: (Float) -> Unit): Result<Unit>

    /** Removes model [id]'s files. */
    suspend fun delete(id: String): Result<Unit>

    /** Stops a download or a generation in flight. */
    fun cancel()

    /**
     * Draws [prompt] and writes it as a PNG into [outDir]. The same [seed] and words give the same
     * picture. Fails with [ImageGenRefused] when the words or the picture are refused: nothing is
     * written then.
     */
    suspend fun generate(
        prompt: String,
        seed: Long,
        size: ImageGenSize,
        outDir: File,
        onStage: (ImageGenStage) -> Unit = {},
    ): Result<File>
}

/** The generator in use. The engine's own replaces [PlaceholderImageGen] when it is wired in. */
object ImageGen {
    @Volatile
    var engine: ImageGenEngine = PlaceholderImageGen()

    /** Whether [engine] is the real generator; the sheet is only offered when it is. */
    val available: Boolean get() = engine !is PlaceholderImageGen
}

/**
 * Stands in for the generator in previews and UI tests: no model, no network. Its "download"
 * only counts, and its picture is a gradient picked by the seed. Never offered to people (see
 * [ImageGen.available]).
 */
class PlaceholderImageGen : ImageGenEngine {
    @Volatile
    private var installed = false

    @Volatile
    private var cancelled = false

    override suspend fun models(): List<ImageGenModel> = listOf(
        ImageGenModel(
            id = "sdxs",
            label = "Standard",
            bytes = 1_207_088_582L,
            ramMb = 1_800L,
            installed = installed,
            licenseName = "CreativeML Open RAIL++-M",
            licenseUrl = "https://huggingface.co/spaces/CompVis/stable-diffusion-license",
            licenseNotice = "This model may not be used to break the law, to harm or exploit minors, to harass, " +
                "defame or deceive people, to impersonate a real person without consent, to spread false " +
                "information meant to harm, or to give medical advice. You are responsible for the pictures " +
                "you make with it.",
        ),
    )

    override suspend fun download(id: String, onProgress: (Float) -> Unit): Result<Unit> = runCatching {
        cancelled = false
        for (step in 0..20) {
            if (cancelled) error("Cancelled")
            onProgress(step / 20f)
            delay(60)
        }
        installed = true
    }

    override suspend fun delete(id: String): Result<Unit> = runCatching { installed = false }

    override fun cancel() {
        cancelled = true
    }

    override suspend fun generate(
        prompt: String,
        seed: Long,
        size: ImageGenSize,
        outDir: File,
        onStage: (ImageGenStage) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            cancelled = false
            if (!installed) error("Download the model first.")
            if (prompt.isBlank()) error("Describe the picture first.")
            for (stage in ImageGenStage.entries) {
                if (cancelled) error("Cancelled")
                onStage(stage)
                delay(150)
            }
            val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            val hue = ((seed % 360 + 360) % 360).toFloat()
            val from = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.9f))
            val to = android.graphics.Color.HSVToColor(floatArrayOf((hue + 80f) % 360f, 0.7f, 0.5f))
            val paint = Paint().apply {
                shader = LinearGradient(0f, 0f, size.width.toFloat(), size.height.toFloat(), from, to, Shader.TileMode.CLAMP)
            }
            Canvas(bitmap).drawRect(0f, 0f, size.width.toFloat(), size.height.toFloat(), paint)
            outDir.mkdirs()
            val file = File(outDir, "imagine-${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            file
        }
    }
}
