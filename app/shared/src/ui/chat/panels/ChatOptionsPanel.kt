package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.ui.settings.SettingsLink
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.NavSwitch
import io.github.kineks0_0.luminaweave.ui.components.modelIcon
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.DrawableResource

private class ChatOption(val icon: DrawableResource, val label: String, val panel: Panel)

@Composable
internal fun ChatOptionsPanel(state: AppState, go: (Panel?) -> Unit) {
    val chat = state.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("会话选项", Modifier.weight(1f), style = PanelTitleStyle)
        Row(Modifier.clickable(role = Role.Button) { state.show(chat.role) }.heightIn(min = TouchTarget),
            verticalAlignment = Alignment.CenterVertically) {
            Text("角色详情", style = TypeScale.Label)
            Glyph(AppIcons.ChevronRight, size = IconSizes.Compact)
        }
    }
    val options = buildList {
        add(ChatOption(AppIcons.Book, "世界书", Panel.Books))
        add(ChatOption(AppIcons.Document, "正则", Panel.Regex))
        add(ChatOption(AppIcons.Sliders, "预设", Panel.Preset))
        add(ChatOption(AppIcons.ListChecks, "记忆摘要", Panel.Memory))
        if (state.plugins.chatPlugins.isNotEmpty() || (chat.tavernEnabled && chat.role.tavernScripts.isNotEmpty())) {
            add(ChatOption(AppIcons.Grid, "会话插件", Panel.Plugins))
        }
        if (chat.openings.size > 1) add(ChatOption(AppIcons.Chat, "开场白", Panel.Opening))
        if (chat.branches.size > 1) add(ChatOption(AppIcons.Branch, "分支总览", Panel.Overview))
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = Spacing.Sm.size
        val cardWidth = (maxWidth - gap) / 2
        val titleWidth = with(LocalDensity.current) { TypeScale.Label.fontSize.toDp() * 4 }
        val showIcons = cardWidth >= titleWidth + IconSize + gap + Spacing.Md.size * 2
        val cellWidth = with(LocalDensity.current) { maxOf(TouchTarget, TypeScale.Caption.fontSize.toDp() * 4) }
        val columns = if (maxWidth >= cellWidth * 4 + gap * 3) 4 else 3
        Column {
            Row(Modifier.fillMaxWidth().padding(vertical = gap), horizontalArrangement = Arrangement.spacedBy(gap)) {
                val modelIcon = if (showIcons) state.library.modelIcon(state.library.models[chat.id]) else null
                val persona = state.library.name(state.library.persona(chat)) ?: "未选择"
                OptionCard(modelIcon, "聊天模型", state.modelName) { go(Panel.Model) }
                OptionCard(if (showIcons) AppIcons.User else null, "我的身份", persona) { go(Panel.Persona) }
            }
            OptionGrid(options, columns, go)
        }
    }
    HorizontalDivider(Modifier.padding(vertical = Spacing.Sm.size))
    var diagnosing by remember(chat) { mutableStateOf(false) }
    SettingsLink("角色卡诊断") { diagnosing = true }
    if (diagnosing) CardDiagnostics(state, { diagnosing = false }) {
        diagnosing = false
        go(Panel.Plugins)
    }
    val current = state.art.wallpaper(chat)
    SettingsLink("对话背景", when {
        current != null -> if (current.picture == null) "无背景" else "自定义"
        state.art.wallpaper(chat, role = true)?.picture != null -> "跟随角色"
        else -> "无背景"
    }) { go(Panel.Wallpaper) }
    NavSwitch(state)
}

@Composable
private fun RowScope.OptionCard(icon: DrawableResource?, label: String, value: String, click: () -> Unit) {
    Row(Modifier.weight(1f).clip(RoundedCornerShape(PanelRadius)).background(Quiet)
        .clickable(role = Role.Button, onClick = click).heightIn(min = 72.dp).padding(Spacing.Md.size),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
        if (icon != null) Glyph(icon, tint = Color.Unspecified)
        Column {
            Text(label, style = TypeScale.Label, fontWeight = Title)
            Text(value, style = NoteTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun OptionGrid(options: List<ChatOption>, columns: Int, go: (Panel) -> Unit) {
    for (row in options.chunked(columns)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
            for (option in row) {
                Column(Modifier.weight(1f).clip(RoundedCornerShape(CompactCardRadius))
                    .clickable(role = Role.Button) { go(option.panel) }.heightIn(min = 78.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size, Alignment.CenterVertically)) {
                    Glyph(option.icon)
                    Text(option.label, style = TypeScale.Caption, textAlign = TextAlign.Center)
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
