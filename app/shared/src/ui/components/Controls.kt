package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

@Composable
internal fun LockedSwitch(checked: Boolean) {
    Glyph(AppIcons.Warning, if (checked) "原已开启，当前不支持" else "原已关闭，当前不支持",
        IconSizes.Compact, WarningInk)
    Spacer(Modifier.width(IconGap))
    SwitchIndicator(checked, enabled = false)
}

@Composable
internal fun UnsupportedRow(title: String, reason: String, checked: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = IconGap)) {
            Text(title, style = RowTextStyle)
            Text("已停用 · $reason", style = NoteTextStyle, color = Muted)
        }
        LockedSwitch(checked)
    }
}

@Composable
internal fun Glyph(asset: DrawableResource, label: String? = null, size: Int? = null, tint: Color = Ink) {
    val color = if (tint == Color.Unspecified && LocalDarkTheme.current && asset !in AppIcons.colorLogos) Ink else tint
    val vector = AppIcons.vector(asset)
    val painter = if (vector != null) rememberVectorPainter(vector) else painterResource(asset)
    Icon(painter, label, Modifier.size(size?.dp ?: IconSize), tint = color)
}

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    background: Color = LocalStyles.current.button,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit
) {
    Button(onClick, modifier.pressFeedback(interactionSource), enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = background.foreground()),
        contentPadding = contentPadding, interactionSource = interactionSource, content = content)
}

@Composable
internal fun Action(text: String, click: () -> Unit) {
    PrimaryButton(click, Modifier.fillMaxWidth().height(ActionHeight)) {
        Text(text, style = LocalTextStyle.current.merge(SubheadingStyle))
    }
}

@Composable
internal fun Heading(state: AppState, tab: Tab, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.Lg.size, bottom = RowPadding).heightIn(min = TouchTarget),
        verticalAlignment = Alignment.CenterVertically) {
        if (!state.showNav) IconButton({ state.tab = Tab.Chat }) {
            Glyph(AppIcons.ChevronLeft, "返回聊天")
        }
        Text(tab.label, Modifier.weight(1f), style = PageTitleStyle)
        Row(Modifier.offset(x = ActionInset), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable
internal fun GridSwitch(grid: Boolean, modifier: Modifier = Modifier, toggle: () -> Unit) {
    IconButton(toggle, modifier) {
        Crossfade(grid, animationSpec = tween(FeedbackMillis)) { showGrid ->
            if (showGrid) Glyph(AppIcons.List, "切换到列表") else Glyph(AppIcons.Grid, "切换到网格")
        }
    }
}

@Composable
internal fun SegmentedTabs(
    selected: Int, slots: Float, modifier: Modifier = Modifier.padding(vertical = Spacing.Sm.size),
    pager: TabPagerState? = null, content: @Composable RowScope.() -> Unit
) {
    Row(modifier.fillMaxWidth().selectableGroup().background(Soft, CircleShape).padding(3.dp)
        .selectionPill(selected, slots, if (LocalStyles.current.selected) SelectionColor else PageSurface, pager = pager), content = content)
}

@Composable
internal fun RowScope.SegmentTab(
    label: String, selected: Boolean, enabled: Boolean = true, weight: Float = 1f,
    large: Boolean = false, select: () -> Unit
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    Box(Modifier.weight(weight).clip(CircleShape)
        .selectable(selected, interactionSource = interactions, indication = null,
            enabled = enabled, role = Role.Tab, onClick = select)
        .padding(vertical = if (large) 9.dp else 10.dp), contentAlignment = Alignment.Center) {
        val color by animateColorAsState(when {
            selected && LocalStyles.current.selected -> SelectionColor.foreground()
            selected || (enabled && (hovered || focused)) -> Ink
            enabled -> Muted
            else -> Muted.copy(alpha = Opacity.DisabledTab)
        }, motionTween(FeedbackMillis))
        Text(label, Modifier.pressFeedback(interactions), fontSize = if (large) ValueTextSize else SectionTextStyle.fontSize,
            fontWeight = if (selected) Title else null, color = color)
    }
}

@Composable
internal fun CheckRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = TouchTarget)
        .toggleable(checked, role = Role.Checkbox, onValueChange = change), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(TouchTarget), contentAlignment = Alignment.Center) {
            CheckIndicator(checked)
        }
        Text(label, fontSize = ValueTextSize)
    }
}

@Composable
internal fun CheckIndicator(checked: Boolean, enabled: Boolean = true) {
    val shape = RoundedCornerShape(28)
    val fill = MaterialTheme.colorScheme.primary
    val color by animateColorAsState(if (checked) fill else Color.Transparent, motionTween(FeedbackMillis))
    Box(Modifier.size(IconSizes.Medium.dp).alpha(if (enabled) 1f else Opacity.DisabledIcon)
        .background(color, shape).border(StrokeWidth.Strong, if (checked) fill else Muted, shape),
        contentAlignment = Alignment.Center) {
        if (checked) Glyph(AppIcons.Check, size = IconSizes.Small, tint = MaterialTheme.colorScheme.onPrimary)
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = RowTextStyle)
        SwitchIndicator(checked)
    }
}

@Composable
internal fun SwitchControl(
    label: String, checked: Boolean, enabled: Boolean = true, compact: Boolean = false, change: (Boolean) -> Unit
) {
    Box(Modifier.sizeIn(minWidth = TouchTarget, minHeight = TouchTarget)
        .semantics { contentDescription = label }
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        contentAlignment = Alignment.Center) {
        SwitchIndicator(checked, enabled, if (compact) Modifier.scale(CompactSwitchScale) else Modifier)
    }
}

@Composable
internal fun SwitchIndicator(checked: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier) {
    Switch(checked, onCheckedChange = null, modifier = modifier, enabled = enabled, colors = SwitchDefaults.colors(
        uncheckedTrackColor = Soft, uncheckedBorderColor = Soft, uncheckedThumbColor = Muted
    ))
}

@Composable
internal fun NavSwitch(state: AppState) {
    SwitchRow("显示底部导航", state.showNav) { state.showNav = it }
}

@Composable
internal fun SearchRow(hint: String, query: String, change: (String) -> Unit,
                       modifier: Modifier = Modifier, autoFocus: Boolean = false, action: @Composable () -> Unit = {}) {
    val focus = remember { FocusRequester() }
    if (autoFocus) LaunchedEffect(focus) { focus.requestFocus() }
    Row(modifier.fillMaxWidth().padding(vertical = RowPadding), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = TouchTarget).inputBackground(CircleShape)
            .padding(start = Spacing.Lg.size, end = if (query.isEmpty()) Spacing.Lg.size else Spacing.Xs.size),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(AppIcons.Search, size = IconSizes.Medium, tint = Muted)
            val input = rememberInputState(query, change = change)
            BasicTextField(input.state, Modifier.weight(1f).padding(start = IconGap).focusRequester(focus),
                inputTransformation = input, lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(Ink), textStyle = SearchTextStyle.copy(color = Ink),
                decorator = { field ->
                    Box {
                        if (query.isEmpty()) Text(hint, color = Muted, maxLines = 1, lineHeight = SearchTextStyle.lineHeight)
                        field()
                    }
                })
            if (query.isNotEmpty()) IconButton({
                change("")
                focus.requestFocus()
            }, Modifier.size(TouchTarget)) {
                Glyph(AppIcons.Close, "清空$hint", IconSizes.Compact, Muted)
            }
        }
        action()
    }
}
