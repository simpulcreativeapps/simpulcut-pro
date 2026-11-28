package io.github.artcraftandroid.capcraft.ui.common.kit

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Spacing of every sheet (riset/redesign-ux.md 3.1). Nothing else in sheet layouts. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
}

/** Corner radii. */
object Radius {
    val chip = 8.dp
    val control = 12.dp
    val card = 12.dp
    val tile = 8.dp
    val sheet = 16.dp
}

/** Control sizes: everything a finger presses is at least [touch]. */
object Size {
    val touch = 48.dp
    val chipHeight = 32.dp
    val segmentHeight = 40.dp
    val buttonHeight = 48.dp
    val icon = 20.dp
    val iconSmall = 16.dp
    val headerHeight = 56.dp
    val actionBarHeight = 72.dp
    val tile = 64.dp
}

/** The three sheet sizes. */
enum class SheetSize { Compact, Medium, Tall }

/** How tall a sheet of [size] is on a screen [screen] tall (Tall is decided by the editor's layout). */
fun sheetHeight(size: SheetSize, screen: Dp, tall: Dp): Dp = when (size) {
    SheetSize.Compact -> 240.dp
    SheetSize.Medium -> (screen * 0.40f).coerceIn(300.dp, 360.dp)
    SheetSize.Tall -> tall
}

/** The size a panel asking for [height] gets: short ones compact, the rest medium. */
fun sizeFor(height: Dp): SheetSize = if (height <= 250.dp) SheetSize.Compact else SheetSize.Medium
