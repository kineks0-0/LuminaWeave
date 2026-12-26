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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class IconMenuPosition : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(TransformOrigin.Center)
        private set

    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
    ): IntOffset {
        val (width, height) = popupContentSize
        val left = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - width else anchorBounds.left
        val top = if (anchorBounds.top + height <= windowSize.height) anchorBounds.top else anchorBounds.bottom - height
        val x = left.coerceIn(0, (windowSize.width - width).coerceAtLeast(0))
        val y = top.coerceIn(0, (windowSize.height - height).coerceAtLeast(0))
        transformOrigin = TransformOrigin((anchorBounds.center.x - x).toFloat() / width,
            (anchorBounds.center.y - y).toFloat() / height)
        return IntOffset(x, y)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PopupMenu(
    expanded: Boolean, dismiss: () -> Unit, overIcon: Boolean = false, content: @Composable PopupMenuScope.() -> Unit
) {
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = expanded
    if (!visible.currentState && !visible.targetState) return
    val position = if (overIcon) remember { IconMenuPosition() }
        else MenuDefaults.rememberDropdownMenuPopupPositionProvider(MenuAnchorPosition.Below)
    Popup(position, dismiss, PopupProperties(focusable = true)) {
        val transition = rememberTransition(visible, label = "PopupMenu")
        val progress by transition.animateFloat({ motionTween(if (targetState) FeedbackMillis else PressMillis) }) {
            if (it) 1f else 0f
        }
        // 淡入时给投影预留绘制空间，菜单尺寸和点击范围不变。
        Surface(Modifier.graphicsLayer {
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
                   destructive: Boolean = false, click: () -> Unit) {
        val color = when {
            !enabled -> Ink.copy(alpha = .38f)
            destructive -> MaterialTheme.colorScheme.error
            else -> Ink
        }
        MenuRow(label, Modifier.clickable(enabled = enabled, role = Role.Button) {
            dismiss()
            click()
        }, icon = icon, color = color)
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
                    color: Color = Ink, checked: Boolean? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = TouchTarget)
        .padding(horizontal = Spacing.Lg.size, vertical = Spacing.Sm.size),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(IconGap)) {
        if (icon != null) Glyph(icon, size = IconSizes.Medium, tint = color)
        Text(label, Modifier.weight(1f), style = TypeScale.Caption, color = color)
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
