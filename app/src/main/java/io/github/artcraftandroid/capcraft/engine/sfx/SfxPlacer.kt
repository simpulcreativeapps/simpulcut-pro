// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.artcraftandroid.capcraft.engine.sfx

import io.github.artcraftandroid.capcraft.engine.Busy
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel
import io.github.artcraftandroid.capcraft.ui.editor.panels.soundFxCatalog
import io.github.artcraftandroid.capcraft.ui.editor.panels.soundFxFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Puts a sound effect found from words on the timeline: the app's own Sound FX library (made in
 * the app, nothing downloaded), searched by [SfxSearch], added the way the Sound FX panel adds one.
 * A later "generate" source plugs in at [Source].
 */
object SfxPlacer {
    /** Where a sound for a query comes from: a file in the project and the name its clip gets. */
    fun interface Source {
        /** Blocking; null when this source has nothing for [query]. */
        fun fileFor(projectPath: String, query: String): Pair<java.io.File, String>?
    }

    /** The built-in library: only sounds the Sound FX panel really has. */
    val Library = Source { projectPath, query ->
        val have = soundFxCatalog().map { it.first }.toSet()
        val entry = SfxSearch.rank(query)
            .firstOrNull { it.score >= SfxSearch.THRESHOLD && it.entry.name in have }
            ?.entry ?: return@Source null
        soundFxFile(projectPath, entry.name)?.let { it to entry.name }
    }

    /** The library sound [query] would place, without placing it: for showing a plan first. */
    fun preview(query: String): String? {
        val have = soundFxCatalog().map { it.first }.toSet()
        return SfxSearch.rank(query).firstOrNull { it.score >= SfxSearch.THRESHOLD && it.entry.name in have }?.entry?.name
    }

    /**
     * Finds the best sound for [query] and adds it as an audio clip at [atUs], at [volumePercent]
     * (0 to 200) when given. Returns the placed sound's name. The add and the naming are the two
     * undo steps the Sound FX panel also makes; the volume rides in the naming step.
     */
    suspend fun place(
        vm: EditorViewModel,
        query: String,
        atUs: Long,
        volumePercent: Int? = null,
        source: Source = Library,
    ): Result<String> = placeCounted(vm, query, atUs, volumePercent, source).map { it.first }

    /**
     * [place], also saying how many undo steps it really made: 2 (add, then name and volume) or 1
     * when the engine did not hand back the new clip's id.
     */
    suspend fun placeCounted(
        vm: EditorViewModel,
        query: String,
        atUs: Long,
        volumePercent: Int? = null,
        source: Source = Library,
    ): Result<Pair<String, Int>> {
        val session = vm.session ?: return Result.failure(IllegalStateException("No project is open."))
        val asked = query.trim().take(80)
        if (asked.isEmpty()) return Result.failure(IllegalArgumentException("Say which sound effect."))
        val result = Busy.track {
            val made = withContext(Threads.thumbnails) { source.fileFor(vm.path, asked) }
                ?: return@track Result.failure<Triple<String, io.github.artcraftandroid.capcraft.core.TimelineView, Int>>(
                    NoSuchElementException("No sound effect matches \"$asked\"."),
                )
            val (file, name) = made
            withContext(Threads.commands) {
                runCatching {
                    val added = session.addAudio(session.importSound(file.absolutePath).id, atUs.coerceAtLeast(0L))
                    val id = added.createdId
                    val view = if (id.isEmpty()) added else {
                        val patch = JSONObject().put("name", name)
                        if (volumePercent != null) patch.put("volume", volumePercent.coerceIn(0, 200) / 100.0)
                        session.apply(JSONObject().put("op", "updateClip").put("clipId", id).put("patch", patch).toString(), null)
                    }
                    Triple(name, view, if (id.isEmpty()) 1 else 2)
                }
            }
        }
        return result.map { (name, view, undoSteps) ->
            withContext(Dispatchers.Main) { vm.applyView(view) }
            name to undoSteps
        }
    }
}
