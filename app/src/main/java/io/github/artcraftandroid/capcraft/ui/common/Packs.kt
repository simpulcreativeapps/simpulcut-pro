package io.github.artcraftandroid.capcraft.ui.common

import io.github.artcraftandroid.capcraft.core.beatsPackCancel
import io.github.artcraftandroid.capcraft.core.beatsPackDelete
import io.github.artcraftandroid.capcraft.core.beatsPackDownload
import io.github.artcraftandroid.capcraft.core.beatsPackStatus
import io.github.artcraftandroid.capcraft.core.selectPackCancel
import io.github.artcraftandroid.capcraft.core.selectPackDelete
import io.github.artcraftandroid.capcraft.core.selectPackDownload
import io.github.artcraftandroid.capcraft.core.selectPackStatus

/** Every downloadable AI pack the app offers, one instance each so its state is shared. */
object Packs {
    val beats = ModelPack(
        id = "beats-ai",
        title = "AI beat detection",
        pitch = "Finds the beat and the bars of a song more surely.",
        installed = { beatsPackStatus().installed },
        downloadBytes = { beatsPackStatus().downloadBytes.toLong() },
        start = { beatsPackDownload(it) },
        stop = { beatsPackCancel() },
        remove = { beatsPackDelete() },
    )

    val select = ModelPack(
        id = "select-edgetam",
        title = "Select object",
        pitch = "Pick any thing with a tap and follow it through a clip.",
        installed = { selectPackStatus().installed },
        downloadBytes = { selectPackStatus().downloadBytes.toLong() },
        start = { selectPackDownload(it) },
        stop = { selectPackCancel() },
        remove = { selectPackDelete() },
    )
}
