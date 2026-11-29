package io.github.artcraftandroid.capcraft.ui.common

import io.github.artcraftandroid.capcraft.core.beatsPackCancel
import io.github.artcraftandroid.capcraft.core.beatsPackDelete
import io.github.artcraftandroid.capcraft.core.beatsPackDownload
import io.github.artcraftandroid.capcraft.core.beatsPackStatus
import io.github.artcraftandroid.capcraft.core.selectPackCancel
import io.github.artcraftandroid.capcraft.core.selectPackDelete
import io.github.artcraftandroid.capcraft.core.selectPackDownload
import io.github.artcraftandroid.capcraft.core.selectPackStatus
import io.github.artcraftandroid.capcraft.core.eraserPackCancel
import io.github.artcraftandroid.capcraft.core.eraserPackDelete
import io.github.artcraftandroid.capcraft.core.eraserPackDownload
import io.github.artcraftandroid.capcraft.core.eraserPackStatus
import io.github.artcraftandroid.capcraft.core.autoblurPackCancel
import io.github.artcraftandroid.capcraft.core.autoblurPackDelete
import io.github.artcraftandroid.capcraft.core.autoblurPackDownload
import io.github.artcraftandroid.capcraft.core.autoblurPackStatus
import io.github.artcraftandroid.capcraft.core.depthzoomPackCancel
import io.github.artcraftandroid.capcraft.core.depthzoomPackDelete
import io.github.artcraftandroid.capcraft.core.depthzoomPackDownload
import io.github.artcraftandroid.capcraft.core.depthzoomPackStatus
import io.github.artcraftandroid.capcraft.core.cancelStudioDownload
import io.github.artcraftandroid.capcraft.core.deleteStudioModel
import io.github.artcraftandroid.capcraft.core.downloadStudioModel
import io.github.artcraftandroid.capcraft.core.studioModelStatus
import io.github.artcraftandroid.capcraft.core.restoreModelStatus
import io.github.artcraftandroid.capcraft.core.downloadRestoreModel
import io.github.artcraftandroid.capcraft.core.cancelRestoreDownload
import io.github.artcraftandroid.capcraft.core.deleteRestoreModel

/** Every downloadable AI pack the app offers, one instance each so its state is shared. */
object Packs {
    val beats = ModelPack(
        id = "beats-ai",
        title = "Beat finder",
        pitch = "Needed to cut and ramp exactly on the music's beat.",
        installed = { beatsPackStatus().installed },
        downloadBytes = { beatsPackStatus().downloadBytes.toLong() },
        start = { beatsPackDownload(it) },
        stop = { beatsPackCancel() },
        remove = { beatsPackDelete() },
    )

    val select = ModelPack(
        id = "select-edgetam",
        title = "Object picker",
        pitch = "Needed to pick objects with a tap and follow them through a clip.",
        installed = { selectPackStatus().installed },
        downloadBytes = { selectPackStatus().downloadBytes.toLong() },
        start = { selectPackDownload(it) },
        stop = { selectPackCancel() },
        remove = { selectPackDelete() },
        ramMb = 450,
    )

    val eraser = ModelPack(
        id = "eraser",
        title = "Magic Eraser",
        pitch = "Needed to take things out and fill in what was behind.",
        installed = { eraserPackStatus().standardInstalled },
        downloadBytes = { eraserPackStatus().standardDownloadBytes.toLong() },
        start = { eraserPackDownload(false, it) },
        stop = { eraserPackCancel() },
        remove = { eraserPackDelete(false) },
    )

    val eraserHq = ModelPack(
        id = "eraser-hq",
        title = "High quality fill",
        pitch = "Better fills on big areas of a photo. Slower.",
        installed = { eraserPackStatus().hqInstalled },
        downloadBytes = { eraserPackStatus().hqDownloadBytes.toLong() },
        start = { eraserPackDownload(true, it) },
        stop = { eraserPackCancel() },
        remove = { eraserPackDelete(true) },
        ramMb = 900,
    )

    val autoblurPlates = ModelPack(
        id = "autoblur-plates",
        title = "Plate finder",
        pitch = "Needed to find number plates to blur. Faces need no download.",
        installed = { autoblurPackStatus().installed },
        downloadBytes = { autoblurPackStatus().downloadBytes.toLong() },
        start = { autoblurPackDownload(it) },
        stop = { autoblurPackCancel() },
        remove = { autoblurPackDelete() },
    )

    val depth = ModelPack(
        id = "depthzoom-depth",
        title = "Depth reader",
        pitch = "Needed to read a photo's depth for 3D Zoom.",
        installed = { depthzoomPackStatus().installed },
        downloadBytes = { depthzoomPackStatus().downloadBytes.toLong() },
        start = { depthzoomPackDownload(it) },
        stop = { depthzoomPackCancel() },
        remove = { depthzoomPackDelete() },
        ramMb = 450,
    )

    val restore = ModelPack(
        id = "studio-sidon",
        title = "Studio voice",
        pitch = "Rebuilds the voice like a studio mic: noise and echo out, the top end back. About 1–2 minutes per minute of audio.",
        installed = { restoreModelStatus().installed },
        downloadBytes = { restoreModelStatus().downloadBytes.toLong() },
        start = { downloadRestoreModel(it) },
        stop = { cancelRestoreDownload() },
        remove = { deleteRestoreModel() },
        ramMb = 1000,
    )

    val studio = ModelPack(
        id = "studio-dpdfnet",
        title = "Studio voice cleaner",
        pitch = "Optional: a cleaner studio voice than the built-in one.",
        installed = { studioModelStatus().installed },
        downloadBytes = { studioModelStatus().downloadBytes.toLong() },
        start = { downloadStudioModel(it) },
        stop = { cancelStudioDownload() },
        remove = { deleteStudioModel() },
    )
}
