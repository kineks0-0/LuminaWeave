package io.github.kineks0_0.luminaweave.ui.settings.appearance

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.display.*
import io.github.kineks0_0.luminaweave.ui.chat.components.message.webParagraph
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.render.LocalParagraphGap
import io.github.kineks0_0.luminaweave.ui.render.ParagraphText
import io.github.kineks0_0.luminaweave.ui.render.animation.userBubble
import io.github.kineks0_0.luminaweave.ui.render.replyBubble
import io.github.kineks0_0.luminaweave.ui.render.webReply
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsSection
import io.github.kineks0_0.luminaweave.ui.theme.*

private enum class ChatStyleTab(val title: String) { Bubble("气泡"), Text("文字排版"), Gap("消息间距") }

@Composable
internal fun ChatStylePage(
    state: AppState, initialNight: Boolean = LocalDarkTheme.current,
    back: () -> Unit = { state.panel = Panel.Display }
) {
    var user by remember { mutableStateOf(true) }
    var group by remember { mutableStateOf(ChatStyleTab.Bubble) }
    val settings = state.styles
    var night by remember { mutableStateOf(initialNight) }
    val colors = remember(settings, night) { StyleColors(settings, night) }
    DetailPage("聊天外观", back, actions = {
        var expanded by remember { mutableStateOf(false) }
        TextButton({ expanded = true }) {
            Text(if (night) "深色" else "浅色")
            MenuArrow(expanded, "预览配色")
        }
        PopupMenu(expanded, { expanded = false }) {
            Option("浅色", !night) { night = false }
            Option("深色", night) { night = true }
        }
    }) {
        SegmentedTabs(group.ordinal, ChatStyleTab.entries.size.toFloat()) {
            ChatStyleTab.entries.forEach { tab -> SegmentTab(tab.title, group == tab) { group = tab } }
        }
        if (group != ChatStyleTab.Gap) {
            SegmentedTabs(if (user) 0 else 1, 2f) {
                SegmentTab("我的消息", user) { user = true }
                SegmentTab("AI 回复", !user) { user = false }
            }
        }
        key(group, user) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val pin = maxHeight >= 420.dp
                val target = when (group) {
                    ChatStyleTab.Bubble -> if (user) 120.dp else 290.dp
                    ChatStyleTab.Text -> 212.dp
                    ChatStyleTab.Gap -> 160.dp
                }
                val height = if (pin) minOf(target, maxHeight * .48f) else target
                Column(if (pin) Modifier else Modifier.verticalScroll(rememberScrollState())) {
                    val shape = RoundedCornerShape(PanelRadius)
                    Box(Modifier.fillMaxWidth().height(height).background(colors.page, shape).border(1.dp, Soft, shape)
                        .padding(12.dp).verticalScroll(rememberScrollState()), contentAlignment = Alignment.CenterStart) {
                        CompositionLocalProvider(LocalStyles provides colors) {
                            when (group) {
                                ChatStyleTab.Bubble -> BubbleSample(user)
                                ChatStyleTab.Text -> TypeSample(user)
                                ChatStyleTab.Gap -> ChatSample()
                            }
                        }
                    }
                    Column((if (pin) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier)
                        .padding(bottom = GroupSpacing)) {
                        when (group) {
                            ChatStyleTab.Bubble -> BubbleControls(state, user, colors)
                            ChatStyleTab.Text -> TypeControls(state, user, colors)
                            ChatStyleTab.Gap -> {
                                SettingsSection("消息间距  ${settings.gap} dp") {
                                    TextButton({ state.changeStyles(settings.copy(gap = 27)) }) { Text("重置") }
                                }
                                StepSlider("消息间距", (0..48).map { "$it dp" }, settings.gap) {
                                    state.changeStyles(settings.copy(gap = it))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BubbleControls(state: AppState, user: Boolean, colors: StyleColors) {
    val settings = state.styles
    val spec = settings.bubble(user)
    val role = if (user) Paint.Mine else Paint.Reply
    fun change(value: Bubble) = state.changeStyles(if (user) settings.copy(mine = value) else settings.copy(reply = value))
    SettingsSection(role.label) {
        TextButton({
            val reset = if (colors.night) settings.copy(dark = settings.dark - role)
                else settings.copy(light = settings.light - role)
            state.changeStyles(if (user) reset.copy(mine = Bubble.default(true))
                else reset.copy(reply = Bubble.default(false), wrapWeb = false))
        }) { Text("重置") }
    }
    SwitchRow("显示气泡", spec.enabled) { change(spec.copy(enabled = it)) }
    Column(if (spec.enabled) Modifier else Modifier.alpha(.45f)) {
        if (!user) {
            Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight)
                .toggleable(settings.wrapWeb, enabled = spec.enabled, role = Role.Switch,
                    onValueChange = { state.changeStyles(settings.copy(wrapWeb = it)) }),
                verticalAlignment = Alignment.CenterVertically) {
                Text("气泡包裹网页", Modifier.weight(1f), style = RowTextStyle)
                SwitchIndicator(settings.wrapWeb)
            }
        }
        PaintRow(state, colors, role, "气泡颜色", spec.enabled) { preview ->
            ChatSample(preview, user) { BubbleSample(user) }
        }
        Adjust("最大宽度", if (spec.width == 0) 83 else spec.width, 60..100, { "$it%" }, enabled = spec.enabled) {
            change(spec.copy(width = it))
        }
        Adjust("圆角", spec.radius, 0..32, enabled = spec.enabled) { change(spec.copy(radius = it)) }
        Adjust("水平内边距", spec.horizontal, 0..24, enabled = spec.enabled) { change(spec.copy(horizontal = it)) }
        Adjust("垂直内边距", spec.vertical, 0..24, enabled = spec.enabled) { change(spec.copy(vertical = it)) }
        Adjust("不透明度", spec.opacity, 0..100, { "$it%" }, enabled = spec.enabled) { change(spec.copy(opacity = it)) }
    }
}

@Composable
private fun TypeControls(state: AppState, user: Boolean, colors: StyleColors) {
    val settings = state.styles
    val type = settings.type(user)
    val follows = settings.follows(user)
    val role = if (user) Paint.MyText else Paint.ReplyText
    fun change(value: Typesetting) = state.changeStyles(if (user) settings.copy(myType = value) else settings.copy(replyType = value))
    PaintRow(state, colors, role, "文字颜色") { preview ->
        ChatSample(preview, user) { TypeSample(user) }
    }
    if (colors.text(user).contrast(colors.background(user)) < 4.5f) {
        Text("文字和背景颜色接近，建议恢复自动。", style = NoteTextStyle)
    }
    MenuSetting("排版跟随", settings.follow.label) {
        Follow.entries.forEach { mode ->
            Option(mode.label, settings.follow == mode) { state.changeStyles(settings.copy(follow = mode)) }
        }
    }
    if (!follows) SettingsSection("正文排版") {
        TextButton({ change(Typesetting()) }) { Text("重置") }
    }
    Adjust("字号", type.size, 12..32, { "$it sp" }, follows) { change(type.copy(size = it)) }
    val heights = listOf(0) + (120..220 step 5)
    val labels = heights.map { if (it == 0) "自动" else "${it / 100f} 倍" }
    Adjust("行高", heights.indexOf(type.heightPercent), heights.indices, { labels[it] }, follows) {
        change(type.copy(heightPercent = heights[it]))
    }
    Adjust("字间距", type.spacingQuarters, 0..16, { "${it / 4f} sp" }, follows) { change(type.copy(spacingQuarters = it)) }
    Adjust("段落间距", type.paragraph, 0..32, readOnly = follows) { change(type.copy(paragraph = it)) }
}

@Composable
private fun Adjust(
    name: String, value: Int, range: IntRange, label: (Int) -> String = { "$it dp" },
    readOnly: Boolean = false, enabled: Boolean = true, update: (Int) -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = RowTextStyle)
        Text(label(value), style = SectionTextStyle)
    }
    if (!readOnly) StepSlider(name, range.map(label), value - range.first, enabled = enabled) { update(range.first + it) }
}

@Composable
internal fun ChatSample() {
    val colors = LocalStyles.current
    Column(Modifier.fillMaxWidth()) {
        Text("雨停了，要出去走走吗？", Modifier.replyBubble(), style = colors.message(false))
        Spacer(Modifier.height(ChatStyles.gap.dp))
        Text("一起去看晚霞吧。", Modifier.align(Alignment.End).userBubble(-1), style = colors.message(true))
    }
}

@Composable
private fun ChatSample(colors: StyleColors, user: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().background(colors.page, RoundedCornerShape(PanelRadius)).padding(8.dp)) {
        CompositionLocalProvider(LocalStyles provides colors, content = content)
    }
    if (colors.text(user).contrast(colors.background(user)) < 4.5f) {
        Text("文字和背景颜色接近，建议恢复自动。", style = NoteTextStyle)
    }
}

@Composable
private fun TypeSample(user: Boolean) {
    val style = LocalStyles.current.message(user)
    val text = "路灯在水面上摇晃。\n沿着河边走走吧。\n\n现在出门，还能赶上日落。"
    val modifier = if (user) Modifier.userBubble(-1) else Modifier.replyBubble()
    CompositionLocalProvider(LocalParagraphGap provides ChatStyles.type(user).paragraph) {
        Box(Modifier.fillMaxWidth(), contentAlignment = if (user) Alignment.CenterEnd else Alignment.CenterStart) {
            ParagraphText(text, modifier, style)
        }
    }
}

@Composable
private fun BubbleSample(user: Boolean) {
    val colors = LocalStyles.current
    if (user) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text("雨停了，出去走走吗？", Modifier.userBubble(-1), style = colors.message(true))
        }
        return
    }
    val part = webParagraph(null)
    val ink = if (ChatStyles.wrapReply) colors.background(false).foreground() else colors.ink
    Column(Modifier.webReply().fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("她指了指车站。", part, style = colors.message(false))
        Column(Modifier.fillMaxWidth().background(if (colors.night) Color(0xff30303c) else Color(0xfff0f1f8),
            RoundedCornerShape(12.dp)).padding(10.dp)) {
            val tint = if (colors.night) Color(0xffe0e1f7) else Color(0xff44485e)
            Text("河畔车站", style = TypeScale.Caption, color = tint)
            Spacer(Modifier.padding(vertical = 7.dp).fillMaxWidth(.82f).height(5.dp).background(tint.copy(alpha = .26f), CircleShape))
            BoxWithConstraints {
                val columns = if (maxWidth < 220.dp) 1 else 2
                FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (label in listOf("去海边", "沿河散步")) {
                        Box(Modifier.weight(1f).background(tint.copy(alpha = .09f), RoundedCornerShape(6.dp))
                            .padding(vertical = 3.dp), contentAlignment = Alignment.Center) {
                            Text(label, style = TypeScale.Caption, color = tint)
                        }
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("打开网页", style = TypeScale.Caption, color = ink)
            Text("查看原文", style = TypeScale.Caption, color = ink)
        }
        Text("“还赶得上末班车。”", part, style = colors.message(false))
    }
}
