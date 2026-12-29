package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class OverlayMenuPosition(private val press: IntOffset?, private val sideInset: Int) : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(TransformOrigin.Center)
        private set

    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
    ): IntOffset {
        val (width, height) = popupContentSize
        val origin = if (press != null) anchorBounds.topLeft + press else anchorBounds.center
        val left = if (press != null) pressStart(origin.x, windowSize.width, width)
            else if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - width else anchorBounds.left
        val top = if (press != null) pressStart(origin.y, windowSize.height, height)
            else if (anchorBounds.top + height <= windowSize.height) anchorBounds.top else anchorBounds.bottom - height
        val space = (windowSize.width - width).coerceAtLeast(0)
        val inset = minOf(sideInset, space / 2)
        val x = left.coerceIn(inset, space - inset)
        val y = top.coerceIn(0, (windowSize.height - height).coerceAtLeast(0))
        transformOrigin = TransformOrigin((origin.x - x).toFloat() / width, (origin.y - y).toFloat() / height)
        return IntOffset(x, y)
    }

    private fun pressStart(point: Int, window: Int, menu: Int): Int {
        val shift = ((window / 2 - point) * .15f).roundToInt().coerceIn(-menu / 4, menu / 4)
        return point - menu / 2 + shift
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PopupMenu(
    expanded: Boolean, dismiss: () -> Unit, overIcon: Boolean = false, press: IntOffset? = null,
    content: @Composable PopupMenuScope.() -> Unit
) {
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = expanded
    if (!visible.currentState && !visible.targetState) return
    val inset = if (press != null) Spacing.Xxxl.size else 0.dp
    val insetPx = with(LocalDensity.current) { inset.roundToPx() }
    val menuWidth = if (press != null) with(LocalDensity.current) {
        val available = LocalWindowInfo.current.containerSize.width - 2 * insetPx
        Modifier.widthIn(max = available.coerceAtLeast(0).toDp())
    } else Modifier
    val position = if (overIcon || press != null) remember(press, insetPx) { OverlayMenuPosition(press, insetPx) }
        else MenuDefaults.rememberDropdownMenuPopupPositionProvider(MenuAnchorPosition.Below)
    Popup(position, dismiss, PopupProperties(focusable = true)) {
        val transition = rememberTransition(visible, label = "PopupMenu")
        val progress by transition.animateFloat({ motionTween(if (targetState) FeedbackMillis else PressMillis) }) {
            if (it) 1f else 0f
        }
        // 淡入时给投影预留绘制空间，菜单尺寸和点击范围不变。
        Surface(menuWidth.graphicsLayer {
            transformOrigin = position.transformOrigin
            scaleX = .8f + .2f * progress
            scaleY = scaleX
            alpha = progress
            outsets = LayerOutsets(PopupMenuElevation * 2)
        }, shape = RoundedCornerShape(PopupMenuRadius), color = PanelSurface, shadowElevation = PopupMenuElevation) {
            Column(Modifier.widthIn(min = PopupMenuMinWidth, max = 280.dp).width(IntrinsicSize.Max)
                .padding(vertical = Spacing.Sm.size).verticalScroll(rememberScrollState())) {
                PanelContent { PopupMenuScope(dismiss).content() }
            }
        }
    }
}

internal class PopupMenuScope(private val dismiss: () -> Unit) {
    @Composable
    fun ActionItem(label: String, icon: DrawableResource? = null, enabled: Boolean = true,
                   destructive: Boolean = false, modifier: Modifier = Modifier, click: () -> Unit) {
        val color = when {
            !enabled -> Ink.copy(alpha = .38f)
            destructive -> MaterialTheme.colorScheme.error
            else -> Ink
        }
        MenuRow(label, modifier.clickable(enabled = enabled, role = Role.Button) {
            dismiss()
            click()
        }, icon = icon, color = color)
    }

    @Composable
    fun PageItem(label: String, back: Boolean = false, click: () -> Unit) {
        MenuRow(label, Modifier.clickable(role = Role.Button, onClick = click),
            icon = if (back) AppIcons.ChevronLeft else AppIcons.More, forward = !back)
    }

    @Composable
    fun Option(label: String, selected: Boolean, select: () -> Unit) {
        MenuRow(label, Modifier.selectable(selected, role = Role.RadioButton) {
            dismiss()
            select()
        }, checked = selected)
    }

    @Composable
    fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
        MenuRow(label, Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = change), checked = checked)
    }

    @Composable
    fun Divider() {
        HorizontalDivider(Modifier.padding(horizontal = Spacing.Lg.size, vertical = Spacing.Xs.size),
            color = Ink.copy(alpha = .1f))
    }
}

@Composable
private fun MenuRow(label: String, modifier: Modifier, icon: DrawableResource? = null,
                    color: Color = Ink, checked: Boolean? = null, forward: Boolean = false) {
    Row(modifier.fillMaxWidth().heightIn(min = TouchTarget)
        .padding(horizontal = Spacing.Lg.size, vertical = Spacing.Sm.size),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
        if (icon != null) Glyph(icon, size = IconSizes.Medium, tint = color)
        Text(label, Modifier.weight(1f), style = TypeScale.Caption, color = color)
        if (forward) Glyph(AppIcons.ChevronRight, size = IconSizes.Small, tint = Muted)
        if (checked == true) Glyph(AppIcons.Check, size = IconSizes.Medium)
        else if (checked == false) Spacer(Modifier.size(IconSizes.Medium.dp))
    }
}

@Composable
internal fun MenuArrow(expanded: Boolean, label: String? = null, size: Int = IconSizes.Medium) {
    val angle by animateFloatAsState(if (expanded) 180f else 0f, motionTween(FeedbackMillis))
    Box(Modifier.graphicsLayer { rotationZ = angle }) {
        Glyph(AppIcons.ChevronDown, label, size, Muted)
    }
}

@Composable
internal fun RowScope.MenuTitle(title: String, label: String, style: TextStyle, enabled: Boolean = true,
                                contentPadding: PaddingValues = PaddingValues(0.dp),
                                content: @Composable PopupMenuScope.() -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.weight(1f)) {
        Row(Modifier.clickable(enabled = enabled) { expanded = true }.heightIn(min = TouchTarget).padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f, fill = false), style = LocalTextStyle.current.merge(style),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            MenuArrow(expanded, label)
        }
        PopupMenu(expanded, { expanded = false }, content = content)
    }
}

@Composable
internal fun MenuSetting(label: String, value: String, content: @Composable PopupMenuScope.() -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { expanded = true }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = RowTextStyle)
        Text(value, Modifier.weight(1f).padding(horizontal = IconGap), textAlign = TextAlign.End, color = Muted)
        Box(Modifier.heightIn(min = ItemHeight), contentAlignment = Alignment.Center) {
            MenuArrow(expanded, "切换$label")
            PopupMenu(expanded, { expanded = false }, content = content)
        }
    }
}
