package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel

/**
 * A panel's engine job as the editor keeps it: what it is doing and how far ("Finding the person",
 * 0.4), or null when idle. Held per editor and per panel, not by the panel's sheet, so a job keeps
 * reporting and its result still lands when the sheet is closed and opened again.
 */
internal class PanelJob {
    var state by mutableStateOf<Pair<String, Float>?>(null)
}

private val panelJobs = java.util.WeakHashMap<EditorViewModel, MutableMap<String, PanelJob>>()

/** [vm]'s job for the panel called [key]: the same object every time the panel opens. */
internal fun panelJob(vm: EditorViewModel, key: String): PanelJob =
    synchronized(panelJobs) { panelJobs.getOrPut(vm) { mutableMapOf() }.getOrPut(key) { PanelJob() } }
