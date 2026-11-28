package io.github.artcraftandroid.capcraft.ui.common.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type

/**
 * A sheet's scrolling body inside a [io.github.artcraftandroid.capcraft.ui.editor.panels.PanelFrame]:
 * takes the room left above the action bar, scrolls, and has the kit's padding.
 */
@Composable
fun ColumnScope.SheetBodyColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .padding(horizontal = Space.l).padding(top = Space.m, bottom = Space.m),
        content = content,
    )
}

/**
 * The mini tools for work on the big preview: Add / Remove as a two-part switch (when [adding] is
 * not null), then Undo and Clear.
 */
@Composable
fun ToolIconRow(
    adding: Boolean?,
    onMode: (Boolean) -> Unit,
    onUndo: () -> Unit,
    undoEnabled: Boolean,
    onClear: () -> Unit,
    clearEnabled: Boolean,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        if (adding != null) {
            Row(
                Modifier.height(Size.segmentHeight).clip(RoundedCornerShape(Radius.control)).background(Palette.Chip).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(true to "Add", false to "Remove").forEach { (mode, label) ->
                    val on = adding == mode
                    Row(
                        Modifier.height(Size.segmentHeight - 4.dp).clip(RoundedCornerShape(Radius.control - 2.dp))
                            .background(if (on) Palette.Accent else Color.Transparent)
                            .semantics { role = Role.RadioButton; selected = on }
                            .clickable { onMode(mode) }.padding(horizontal = Space.m),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val ink = if (on) Palette.OnAccent else Palette.Text
                        Glyph(if (mode) LucideIcons.Plus else LucideIcons.Minus, ink, size = Size.iconSmall)
                        Spacer(Modifier.width(6.dp))
                        Text(label, style = Type.Label.copy(color = ink))
                    }
                }
            }
        }
        KitIconButton(LucideIcons.Undo2, "Undo", onUndo, enabled = undoEnabled)
        KitIconButton(LucideIcons.X, "Clear", onClear, enabled = clearEnabled)
        trailing?.invoke(this)
    }
}
