package io.github.artcraftandroid.capcraft.ui.common

import io.github.artcraftandroid.capcraft.core.beatsPackCancel
import io.github.artcraftandroid.capcraft.core.beatsPackDelete
import io.github.artcraftandroid.capcraft.core.beatsPackDownload
import io.github.artcraftandroid.capcraft.core.beatsPackStatus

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
}
