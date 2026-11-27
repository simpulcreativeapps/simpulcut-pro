package io.github.artcraftandroid.capcraft.ui.editor.panels

import androidx.compose.runtime.Composable
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.ui.editor.AiVoiceSeparatorPanel
import io.github.artcraftandroid.capcraft.ui.editor.EditorViewModel

/**
 * Isolate voice / Dual-Engine AI Voice & Background Separator panel (`v0.0.10-beta` / `v0.0.11-beta`):
 * Delegates directly to [AiVoiceSeparatorPanel], providing:
 * - Engine 1: `AI Vocal / Background Separator (UVR MDX-Net)` (`Fast 9482`, `Balanced 3_9662`, `Studio Voc_FT`)
 * - Engine 2: `AI Speech Enhancement (GTCRN · 0.5 MB Fast)`
 * - Output Modes: `Keep Voice`, `Keep Background`, and `Voice + Background (2 Tracks)`
 * - Fluid `SmoothAnimatedProgressBar`, `Elapsed / ETA`, `Restore Original Clip Audio`, instant `Cancel`, and `Copy Log` / `Export .txt`.
 */
@Composable
fun IsolateVoicePanel(vm: EditorViewModel) {
    SimpulLogManager.trace("IsolateVoicePanel", "compose") { "clip=${vm.selectedClip?.id}" }
    AiVoiceSeparatorPanel(vm = vm)
}

