package io.github.artcraftandroid.capcraft.ui.common

/**
 * Tools that are built but not yet tested on phones for this release. Their buttons stay in the
 * bars so people can see what is coming, and say so plainly instead of opening a sheet that may
 * not work yet. Remove an id here once the tool has passed its phone test.
 */
object ComingSoon {
    /** Tool ids held back in 0.3.0-beta ("magiceraser-video": Magic Eraser on video clips only). */
    val TOOLS: Set<String> = setOf(
        "dub",
        "autoblur",
        "depthzoom",
        "magiceraser-video",
        "studio-restore",
        "your-voice",
        "magic-prompt",
    )

    /** Whether [id] is held back. */
    fun has(id: String): Boolean = id in TOOLS

    /** What a held-back tool says when tapped. */
    fun message(name: String): String = "$name is coming soon in an update."
}
