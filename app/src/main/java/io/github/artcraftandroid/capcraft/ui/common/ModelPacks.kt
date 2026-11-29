package io.github.artcraftandroid.capcraft.ui.common

import io.github.artcraftandroid.capcraft.core.SpeechListener
import io.github.artcraftandroid.capcraft.engine.AiVisionModelDownloader
import io.github.artcraftandroid.capcraft.engine.AndroidModelDownloader
import io.github.artcraftandroid.capcraft.engine.ExportAiModelDownloader

/**
 * Every model the app downloads that is not an engine pack, as a [ModelPack], so each one is offered
 * with the same [PackRow] / [DownloadCard] before anything is fetched: no download starts on its own.
 * One pack per model, kept here so a download's state survives the sheet that started it.
 */
object ModelPacks {
    private val packs = HashMap<String, ModelPack>()

    private fun cached(id: String, make: () -> ModelPack): ModelPack = synchronized(packs) { packs.getOrPut(id, make) }

    /** A download that blocks while it works ([fetch] reports a 0..1 share), run on its own thread. */
    private fun blocking(fetch: ((Float) -> Unit) -> Unit): (SpeechListener) -> Unit = { listener ->
        Thread {
            runCatching { fetch { listener.onProgress(it, "download") } }
                .onSuccess { listener.onDone(null) }
                .onFailure { listener.onFailed(it.message ?: "Download failed") }
        }.apply { name = "capcraft-pack-download"; isDaemon = true }.start()
    }

    /** A speech recognition model (Auto captions, Transcript, Enter captions, Remove fillers). */
    fun whisper(id: String, family: String, bytes: Long, language: String): ModelPack = cached("whisper-${id.substringBefore(':')}") {
        ModelPack(
            id = "whisper-${id.substringBefore(':')}",
            title = "Speech recognition · $language",
            pitch = "Needed to turn speech into text",
            installed = { AndroidModelDownloader.isWhisperModelPresent(id) },
            downloadBytes = { bytes },
            start = { listener -> AndroidModelDownloader.downloadSpeechModelAsync(id, family, listener) },
            stop = { AndroidModelDownloader.cancel() },
            remove = {},
        )
    }

    /** The voice separation model Auto lyrics and Separate voice use. */
    val voice: ModelPack by lazy {
        cached("voice-separation") {
            ModelPack(
                id = "voice-separation",
                title = "Voice separation",
                pitch = "Needed to hear the voice over the music",
                installed = { AndroidModelDownloader.isVoiceEnhancementModelPresent() },
                downloadBytes = { AndroidModelDownloader.VOICE_ENHANCEMENT_MODEL.approxBytes },
                start = blocking({ progress -> AndroidModelDownloader.ensureVoiceEnhancementModelBlocking(onProgress = progress) }),
                stop = { AndroidModelDownloader.cancel() },
                remove = {},
            )
        }
    }

    /** The smart brush (Custom removal), read before its first stroke. */
    val smartBrush: ModelPack by lazy {
        cached("smart-brush") {
            ModelPack(
                id = "smart-brush",
                title = "Smart brush",
                pitch = "Needed to find the thing under each brush stroke",
                installed = { AiVisionModelDownloader.isSlimSamPresent() },
                downloadBytes = { AiVisionModelDownloader.MODEL_SLIMSAM_ENCODER.approxBytes + AiVisionModelDownloader.MODEL_SLIMSAM_DECODER.approxBytes },
                start = blocking({ progress -> AiVisionModelDownloader.ensureSlimSamModelsBlocking(onProgress = progress) }),
                stop = { AiVisionModelDownloader.cancel() },
                remove = {},
            )
        }
    }

    /** Video quality / Enhance (super resolution). */
    val enhance: ModelPack by lazy {
        cached("enhance") {
            ModelPack(
                id = "enhance",
                title = "Sharper picture",
                pitch = "Needed to make the picture clearer",
                installed = { AiVisionModelDownloader.isEnhancePresent() },
                downloadBytes = { AiVisionModelDownloader.MODEL_REALESR_ENHANCE.approxBytes },
                start = blocking({ progress -> AiVisionModelDownloader.ensureEnhanceModelBlocking(onProgress = progress) }),
                stop = { AiVisionModelDownloader.cancel() },
                remove = {},
            )
        }
    }

    /** Retouch's face finder. */
    val face: ModelPack by lazy {
        cached("face-landmarks") {
            ModelPack(
                id = "face-landmarks",
                title = "Face finder",
                pitch = "Needed to find faces to retouch",
                installed = { AiVisionModelDownloader.isFaceLandmarkerPresent() },
                downloadBytes = { AiVisionModelDownloader.MODEL_FACE_LANDMARKER.approxBytes },
                start = blocking({ progress -> AiVisionModelDownloader.ensureFaceLandmarkerModelBlocking(onProgress = progress) }),
                stop = { AiVisionModelDownloader.cancel() },
                remove = {},
            )
        }
    }

    /** Export: smooth motion (optical flow) for High. */
    val smoothMotion: ModelPack by lazy {
        cached("export-optical-flow") {
            val spec = ExportAiModelDownloader.RIFE_V4_6
            ModelPack(
                id = "export-optical-flow",
                title = "Smooth motion",
                pitch = "Needed for High smooth motion when exporting",
                installed = { ExportAiModelDownloader.isOpticalFlowModelPresent() },
                downloadBytes = { spec.totalBytes },
                start = blocking({ progress -> ExportAiModelDownloader.downloadModelSpecBlocking(spec = spec, onProgress = progress) }),
                stop = { ExportAiModelDownloader.cancel() },
                remove = {},
            )
        }
    }

    /** Export: AI upscale for High, one per content type and scale. */
    fun upscale(contentType: String, scale: Int): ModelPack = cached("export-upscale-$contentType-$scale") {
        val spec = ExportAiModelDownloader.getUpscaleModelSpec(contentType, scale)
        ModelPack(
            id = "export-upscale-$contentType-$scale",
            title = "AI upscale",
            pitch = "Needed for High upscale when exporting",
            installed = { ExportAiModelDownloader.isUpscaleModelPresent(contentType, scale) },
            downloadBytes = { spec.totalBytes },
            start = blocking({ progress -> ExportAiModelDownloader.downloadModelSpecBlocking(spec = spec, onProgress = progress) }),
            stop = { ExportAiModelDownloader.cancel() },
            remove = {},
        )
    }

    /** The speech model of [model], as the caption and transcript sheets list it. */
    fun whisper(model: io.github.artcraftandroid.capcraft.core.SpeechModel, language: String): ModelPack =
        whisper(model.id, model.family, model.sizeBytes.toLong(), language)

    /** The text-to-speech voices of [model] (Enter captions' voiceover). */
    fun tts(model: io.github.artcraftandroid.capcraft.core.SpeechModel): ModelPack = cached("tts-${model.id}") {
        ModelPack(
            id = "tts-${model.id}",
            title = "Voices for text to speech",
            pitch = "Needed to read your words aloud",
            installed = { runCatching { io.github.artcraftandroid.capcraft.core.voiceModels().firstOrNull { it.id == model.id }?.downloaded }.getOrNull() == true },
            downloadBytes = { model.sizeBytes.toLong() },
            start = { listener -> io.github.artcraftandroid.capcraft.core.downloadSpeechModel(model.id, model.family, listener) },
            stop = { runCatching { io.github.artcraftandroid.capcraft.core.cancelSpeech() } },
            remove = {},
        )
    }

    /** The person cutout model (Remove background's first use, Custom removal's first cutout). */
    val person: ModelPack by lazy {
        cached("person-cutout") {
            ModelPack(
                id = "person-cutout",
                title = "Person cutout",
                pitch = "Needed to find people in the picture",
                installed = { AiVisionModelDownloader.isRvmPresent() },
                downloadBytes = { AiVisionModelDownloader.MODEL_RVM_PERSON.approxBytes },
                start = blocking({ progress -> AiVisionModelDownloader.ensureRvmModelBlocking(onProgress = progress) }),
                stop = { AiVisionModelDownloader.cancel() },
                remove = {},
            )
        }
    }
}
