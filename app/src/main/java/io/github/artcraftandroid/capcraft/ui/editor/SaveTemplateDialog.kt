package io.github.artcraftandroid.capcraft.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.core.saveAsTemplate
import io.github.artcraftandroid.capcraft.engine.Threads
import io.github.artcraftandroid.capcraft.engine.userMessage
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.common.ConfirmDialog
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether the editor's "Save as template" dialog is open. */
object SaveTemplateRequest {
    var open by mutableStateOf(false)
}

/**
 * Names and saves the open project as a template: videos and photos become empty slots, the music,
 * stickers, text, effects and timing stay. Templates run 2 minutes at most.
 */
@Composable
fun SaveTemplateDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    ConfirmDialog(
        text = "Save as template",
        confirm = if (saving) "Saving…" else "Save",
        onDismiss = { if (!saving) onDismiss() },
        content = {
            Column {
                Text(
                    "Keeps this video's look, text, music and timing so you can reuse it with new clips. Your videos and photos are left out. Works for videos up to 2 minutes.",
                    style = Type.Body.copy(color = Palette.TextSecondary),
                )
                Spacer(Modifier.height(14.dp))
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Palette.Card)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    if (name.isEmpty()) Text("Give it a name", style = Type.Body.copy(color = Palette.TextSecondary))
                    BasicTextField(
                        value = name,
                        onValueChange = { name = it.replace("\n", " ").take(60) },
                        singleLine = true,
                        enabled = !saving,
                        textStyle = Type.Body,
                        cursorBrush = SolidColor(Palette.AccentInk),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (saving) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.AccentInk, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Saving the template…", style = Type.Body.copy(color = Palette.TextSecondary))
                    }
                }
            }
        },
    ) {
        val s = vm.session
        if (saving || s == null) return@ConfirmDialog
        val title = name.trim().ifEmpty { "My template" }
        saving = true
        scope.launch {
            runCatching {
                vm.saveNow()
                withContext(Threads.commands) { saveAsTemplate(s, title) }
            }.onSuccess {
                vm.message = "Saved \"${it.name}\". You'll find it in the Templates tab."
                onDismiss()
            }.onFailure {
                if (it is kotlin.coroutines.cancellation.CancellationException) throw it
                vm.message = it.userMessage
                saving = false
            }
        }
    }
}
