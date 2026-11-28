package io.github.artcraftandroid.capcraft.ui.common.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.artcraftandroid.capcraft.ui.Glyph
import io.github.artcraftandroid.capcraft.ui.Palette
import io.github.artcraftandroid.capcraft.ui.Type
import io.github.artcraftandroid.capcraft.ui.LucideIcons
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput

// The shared sheet kit (riset/redesign-ux.md 3.3). Every new or reworked panel is built only from
// these, so choices, actions and states look and behave the same everywhere.

/** A small heading over a control, sentence case; [trailing] for a link such as "Select all". */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = Space.l, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Type.Section, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** Two to four options of which exactly one is chosen, equal widths. */
@Composable
fun SegmentedRow(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier.fillMaxWidth().height(Size.touch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.fillMaxWidth().height(Size.segmentHeight).clip(RoundedCornerShape(Radius.control))
                .background(Palette.Chip).padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            options.forEachIndexed { i, label ->
                val on = i == selected
                Box(
                    Modifier.weight(1f).fillMaxWidth().height(Size.segmentHeight - 4.dp)
                        .clip(RoundedCornerShape(Radius.control - 2.dp))
                        .background(if (on) Palette.Accent else androidx.compose.ui.graphics.Color.Transparent)
                        .semantics { role = Role.RadioButton; this.selected = on }
                        .clickable(enabled = enabled) {
                            if (!on) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(i)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = Type.Label.copy(color = if (!enabled) Palette.Disabled else if (on) Palette.OnAccent else Palette.Text),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** One chip of [ChoiceChips]. */
data class ChipOption(val id: String, val label: String, val icon: ImageVector? = null, val enabled: Boolean = true)

/** Chips that choose: one of many, or several when [multi] (then a check shows on each chosen one). Never actions. */
@Composable
fun ChoiceChips(
    options: List<ChipOption>,
    selected: Set<String>,
    multi: Boolean,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    scroll: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { o -> Chip(o, o.id in selected, multi) { onToggle(o.id) } }
    }
}

@Composable
private fun Chip(o: ChipOption, on: Boolean, multi: Boolean, onClick: () -> Unit) {
    val ink = when {
        !o.enabled -> Palette.Disabled
        on -> Palette.OnAccent
        else -> Palette.Text
    }
    Box(Modifier.height(Size.touch), contentAlignment = Alignment.Center) {
        Row(
            Modifier.height(Size.chipHeight).clip(RoundedCornerShape(Radius.chip))
                .background(if (on) Palette.Accent else Palette.Chip)
                .then(if (on) Modifier else Modifier.border(1.dp, Palette.Hairline, RoundedCornerShape(Radius.chip)))
                .semantics {
                    role = if (multi) Role.Checkbox else Role.RadioButton
                    selected = on
                }
                .clickable(enabled = o.enabled, onClick = onClick)
                .padding(horizontal = if (o.icon != null || (multi && on)) Space.m else Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (multi && on) {
                Glyph(LucideIcons.Check, ink, size = Size.iconSmall)
                Spacer(Modifier.width(6.dp))
            } else if (o.icon != null) {
                Glyph(o.icon, ink, size = Size.iconSmall)
                Spacer(Modifier.width(6.dp))
            }
            Text(o.label, style = Type.Label.copy(color = ink), maxLines = 1)
        }
    }
}

/** The one filled button of a sheet: its main verb. */
@Composable
fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    Row(
        modifier.height(Size.buttonHeight).clip(RoundedCornerShape(Radius.control))
            .background(if (enabled) Palette.Accent else Palette.Field)
            .semantics { role = Role.Button }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Space.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        val ink = if (enabled) Palette.OnAccent else Palette.Disabled
        if (icon != null) {
            Glyph(icon, ink, size = 18.dp)
            Spacer(Modifier.width(Space.s))
        }
        Text(label, style = Type.Label.copy(color = ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A quieter button beside the primary one. */
@Composable
fun SecondaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier.height(Size.buttonHeight).defaultMinSize(minWidth = 96.dp).clip(RoundedCornerShape(Radius.control))
            .background(Palette.Card).border(1.dp, Palette.Hairline, RoundedCornerShape(Radius.control))
            .semantics { role = Role.Button }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Space.l),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = Type.Label.copy(color = if (enabled) Palette.Text else Palette.Disabled), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A low-emphasis action or link. */
@Composable
fun KitTextButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, destructive: Boolean = false) {
    Box(
        modifier.height(Size.touch).clip(RoundedCornerShape(Radius.control))
            .semantics { role = Role.Button }
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = Space.m),
        contentAlignment = Alignment.Center,
    ) {
        val ink = when {
            !enabled -> Palette.Disabled
            destructive -> Palette.Danger
            else -> Palette.AccentInk
        }
        Text(label, style = Type.Label.copy(color = ink), maxLines = 1)
    }
}

/** An icon-only control: a 40 dp circle in a 48 dp target, with its words for TalkBack. */
@Composable
fun KitIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    Box(
        modifier.size(Size.touch).semantics { contentDescription = description; role = Role.Button }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(if (selected) Palette.Accent else Palette.Raised),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, if (!enabled) Palette.Disabled else if (selected) Palette.OnAccent else Palette.Text, size = Size.icon)
        }
    }
}

/** A setting that applies at once: a real switch, the whole row pressable. */
@Composable
fun ToggleRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    support: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp)
            .semantics { role = Role.Switch; stateDescription = if (checked) "On" else "Off" }
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = Type.Body.copy(color = if (enabled) Palette.Text else Palette.Disabled))
            if (support != null) Text(support, style = Type.Support, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(Space.m))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Palette.AccentInk,
                checkedThumbColor = Palette.Panel,
                uncheckedTrackColor = Palette.Field,
                uncheckedBorderColor = Palette.Track,
                uncheckedThumbColor = Palette.TextSecondary,
            ),
        )
    }
}

/** A row with a checkbox, an optional explanation and an optional value at the end. */
@Composable
fun CheckRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    support: String? = null,
    trailing: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = Size.touch)
            .semantics { role = Role.Checkbox; stateDescription = if (checked) "Checked" else "Not checked" }
            .clickable(enabled = enabled) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(20.dp).clip(RoundedCornerShape(4.dp))
                .background(if (checked && enabled) Palette.Accent else androidx.compose.ui.graphics.Color.Transparent)
                .then(if (checked && enabled) Modifier else Modifier.border(1.5.dp, if (enabled) Palette.TextSecondary else Palette.Disabled, RoundedCornerShape(4.dp))),
            contentAlignment = Alignment.Center,
        ) { if (checked && enabled) Glyph(LucideIcons.Check, Palette.OnAccent, size = 14.dp) }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(label, style = Type.Body.copy(color = if (enabled) Palette.Text else Palette.Disabled), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (support != null) Text(support, style = Type.Support, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(Space.s))
            Text(trailing, style = Type.Value)
        }
    }
}

/** A slider with its label and its value always in sight. */
@Composable
fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    reset: Float? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = Type.Body, modifier = Modifier.weight(1f))
            Text(
                format(value),
                style = Type.Value,
                modifier = Modifier.clip(RoundedCornerShape(Radius.chip))
                    .then(if (reset != null) Modifier.clickable { onChange(reset); onDone() } else Modifier)
                    .padding(horizontal = Space.xs, vertical = 2.dp),
            )
        }
        io.github.artcraftandroid.capcraft.ui.editor.panels.CapSlider(
            value = value,
            range = range,
            label = null,
            onChange = onChange,
            onDone = onDone,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Kinds of [InlineNote]. */
enum class NoteKind { Info, Warning, Error }

/** A short note in a sheet, with an optional action at its end. */
@Composable
fun InlineNote(kind: NoteKind, text: String, modifier: Modifier = Modifier, action: Pair<String, () -> Unit>? = null) {
    Row(modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        val (icon, tint) = when (kind) {
            NoteKind.Info -> LucideIcons.Info to Palette.TextSecondary
            NoteKind.Warning -> LucideIcons.TriangleAlert to Palette.Warning
            NoteKind.Error -> LucideIcons.CircleX to Palette.Danger
        }
        Glyph(icon, tint, size = Size.iconSmall)
        Spacer(Modifier.width(Space.s))
        Text(
            text,
            style = Type.Support.copy(color = if (kind == NoteKind.Error) Palette.Danger else Palette.TextSecondary),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (action != null) KitTextButton(action.first, action.second)
    }
}

/** What a sheet shows when there is nothing for it to work on. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: Pair<String, () -> Unit>? = null,
) {
    Column(modifier.fillMaxWidth().padding(vertical = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon, Palette.TextTertiary, size = 32.dp)
        Spacer(Modifier.height(Space.s))
        Text(title, style = Type.BodyStrong, textAlign = TextAlign.Center)
        Text(body, style = Type.Support, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (action != null) {
            Spacer(Modifier.height(Space.m))
            SecondaryButton(action.first, action.second)
        }
    }
}

/** A line telling a job finished, with a check. */
@Composable
fun DoneLine(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Glyph(LucideIcons.CircleCheck, Palette.Success, size = Size.iconSmall)
        Spacer(Modifier.width(Space.s))
        Text(text, style = Type.Support.copy(color = Palette.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The bottom row of a sheet: one primary button and its quieter companions, never scrolling. */
@Composable
fun ActionBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Hairline))
        Row(
            Modifier.fillMaxWidth().heightIn(min = Size.actionBarHeight).padding(horizontal = Space.l, vertical = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** After a job: Undo, hold to compare (when it means something) and Done. */
@Composable
fun RowScope.ResultBar(onUndo: (() -> Unit)?, onDone: () -> Unit, compare: ((Boolean) -> Unit)? = null) {
    if (onUndo != null) SecondaryButton("Undo", onUndo)
    if (compare != null) HoldToCompare(compare)
    Spacer(Modifier.weight(1f))
    PrimaryButton("Done", onDone, Modifier.defaultMinSize(minWidth = 120.dp))
}

/** "Hold to compare": the original shows on the big preview while pressed. */
@Composable
fun HoldToCompare(onHold: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.height(Size.buttonHeight).clip(RoundedCornerShape(Radius.control))
            .background(Palette.Card).border(1.dp, Palette.Hairline, RoundedCornerShape(Radius.control))
            .semantics { role = Role.Button; contentDescription = "Hold to compare with the original" }
            .pointerHold(onHold)
            .padding(horizontal = Space.l),
        contentAlignment = Alignment.Center,
    ) { Text("Hold to compare", style = Type.Label, maxLines = 1) }
}

private fun Modifier.pointerHold(onHold: (Boolean) -> Unit): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        detectTapGestures(onPress = {
            onHold(true)
            tryAwaitRelease()
            onHold(false)
        })
    },
)

/** A scrolling sheet body with the kit's padding. */
@Composable
fun ColumnScope.SheetBody(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().weight(1f).verticalScrollKit().padding(horizontal = Space.l).padding(top = Space.s, bottom = Space.m),
        content = content,
    )
}

@Composable
private fun Modifier.verticalScrollKit(): Modifier = this.verticalScroll(rememberScrollState())

