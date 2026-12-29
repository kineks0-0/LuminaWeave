package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

private enum class DesignTab(val label: String) {
    Spacing("间距"), Type("字体"), Colors("颜色"), Shapes("形状"), Icons("图标"), Controls("控件"), Motion("动效")
}

@Composable
internal fun DesignSystemPage(close: () -> Unit) {
    val tabs = DesignTab.entries
    val pager = rememberTabPagerState(tabs.size)
    val scrolls = remember { tabs.map { ScrollState(0) } }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val samples = remember { ControlSamples() }
    var grid by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<SampleControl?>(null) }
    LaunchedEffect(pager.currentPage, grid) { focus.clearFocus() }
    DetailPage("设计系统", close, contentInset = 0.dp, actions = {
        if (tabs[pager.currentPage] == DesignTab.Controls) GridSwitch(grid) { grid = !grid }
    }) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = Spacing.Sm.size)) {
            val tabWidth = with(LocalDensity.current) { SectionTextStyle.fontSize.toDp() * 2 } + Spacing.Md.size
            if (maxWidth - PageInset * 2 < tabWidth * tabs.size) {
                UnderlineTabs(tabs.map { it.label }, pager, edgePadding = PageInset)
            } else {
                SegmentedTabs(pager.currentPage, tabs.size.toFloat(), Modifier.padding(horizontal = PageInset), pager) {
                    for (tab in tabs) {
                        SegmentTab(tab.label, pager.currentPage == tab.ordinal) {
                            scope.launch { pager.selectTab(tab.ordinal) }
                        }
                    }
                }
            }
        }
        TabPager(pager, Modifier.fillMaxSize()) { index ->
            Column(Modifier.fillMaxSize().verticalScroll(scrolls[index])
                .padding(start = PageInset, end = PageInset, bottom = GroupSpacing)) {
                when (tabs[index]) {
                    DesignTab.Spacing -> SpacingSamples()
                    DesignTab.Type -> TypeSamples()
                    DesignTab.Colors -> ColorSamples()
                    DesignTab.Shapes -> ShapeSamples()
                    DesignTab.Icons -> IconSamples()
                    DesignTab.Controls -> FadeThrough(grid) { showGrid ->
                        if (showGrid) ControlGrid(samples) { detail = it } else Column { ControlList(samples) }
                    }
                    DesignTab.Motion -> MotionSamples(active = pager.settledPage == index)
                }
            }
        }
    }
    DetailOverlay(detail) { selected ->
        DetailPage(selected.title, { detail = null }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ControlExample(selected, samples)
            }
        }
    }
}

@Composable
internal fun SampleGroup(title: String, caption: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = GridGap)
        .border(StrokeWidth.Thin, Soft, RoundedCornerShape(PanelRadius)).padding(Spacing.Lg.size)) {
        FlowRow(Modifier.fillMaxWidth().padding(bottom = RowPadding), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.padding(end = Spacing.Sm.size), style = SubheadingStyle)
            if (caption.isNotEmpty()) Text(caption, style = NoteTextStyle)
        }
        content()
    }
}

@Composable
internal fun <T> SampleGrid(items: List<T>, columnWidth: TextUnit = 92.sp, cell: @Composable ColumnScope.(T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / with(LocalDensity.current) { columnWidth.toDp() }).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.Lg.size)) {
            for (row in items.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                    for (item in row) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { cell(item) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun SampleRow(label: String, value: String, swatch: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(IconGap), verticalAlignment = Alignment.CenterVertically) {
        swatch()
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.padding(end = 8.dp), style = RowTextStyle)
            Text(value, style = NoteTextStyle)
        }
    }
}

@Composable
private fun SpacingSamples() {
    SampleGroup("间距阶梯", "${Spacing.Xs.size.label()} 基准") {
        val nameWidth = with(LocalDensity.current) { TypeScale.Label.fontSize.toDp() * 4 }
        val valueWidth = with(LocalDensity.current) { NoteTextStyle.fontSize.toDp() * 3.25f }
        for (step in Spacing.entries) {
            Row(Modifier.fillMaxWidth().heightIn(min = Spacing.Xxxl.size), verticalAlignment = Alignment.CenterVertically) {
                Text(step.name, Modifier.width(nameWidth), style = TypeScale.Label)
                Box(Modifier.weight(1f).padding(horizontal = Spacing.Sm.size)) {
                    Spacer(Modifier.fillMaxWidth(step.size / Spacing.Section.size).height(10.dp)
                        .background(Ink, RoundedCornerShape(StopRadius)))
                }
                Box(Modifier.width(valueWidth), contentAlignment = Alignment.CenterEnd) {
                    Text(step.size.label(), style = NoteTextStyle)
                }
            }
        }
    }
    SampleGroup("语义间距") {
        for ((label, size) in listOf("页面边距" to PageInset, "分组间距" to GroupSpacing, "图文间距" to IconGap,
            "子项缩进" to NestedInset, "网格间距" to GridGap, "行内边距" to RowPadding, "面板边距" to SheetInset,
            "聊天顶栏" to ChatInset, "聊天正文" to TranscriptInset, "消息间距" to MessageSpacing,
            "气泡水平边距" to BubbleHorizontalPadding, "气泡垂直边距" to BubbleVerticalPadding)) {
            SampleRow(label, size.label()) {
                Row(Modifier.width(64.dp).background(Quiet, RoundedCornerShape(PreviewRadius)).padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(size, Alignment.CenterHorizontally)) {
                    repeat(2) { Spacer(Modifier.size(8.dp, IconSize).background(Ink, CircleShape)) }
                }
            }
        }
    }
    SampleGroup("控件高度") {
        for ((label, height) in listOf("图标点击区" to TouchTarget, "列表行最小高度" to ItemHeight,
            "主按钮" to ActionHeight, "二级页顶栏" to ToolbarHeight)) {
            SampleRow(label, height.label()) {
                Spacer(Modifier.size(64.dp, height).background(Soft, RoundedCornerShape(PreviewRadius)))
            }
        }
    }
}

private fun Dp.label() = "${value.toString().removeSuffix(".0")} dp"

@Composable
private fun TypeSamples() {
    TypeGroup("应用字阶", listOf(
        "页面标题" to PageTitleStyle, "二级标题" to DetailTitleStyle, "小标题" to SubheadingStyle,
        "列表正文" to RowTextStyle, "紧凑正文" to TypeScale.Compact, "分组标题" to SectionTextStyle,
        "辅助说明" to NoteTextStyle, "提示文字" to TextStyle(fontSize = HintTextSize)
    ))
    TypeGroup("聊天与编辑", listOf(
        "用户消息" to UserMessageStyle, "角色回复" to ReplyMessageStyle, "消息输入" to ComposerTextStyle,
        "全文编辑" to EditorTextStyle, "开场白" to ReadingTextStyle, "预设预览" to PreviewTextStyle,
        "记忆摘要" to SummaryTextStyle, "分支摘录" to ExcerptTextStyle, "搜索框" to SearchTextStyle
    ))
    TypeGroup("场景标题", listOf(
        "角色名称" to RoleNameStyle, "空会话" to GreetingStyle, "欢迎标题" to WelcomeTitleStyle,
        "条目标题" to EntryTitleStyle, "聊天标题" to FeatureTitleStyle, "面板标题" to PanelTitleStyle,
        "分支总览" to OverviewTitleStyle, "弹层标题" to SheetTitleStyle
    ))
}

@Composable
private fun TypeGroup(title: String, styles: List<Pair<String, TextStyle>>) {
    SampleGroup(title, "字号 / 行高 (sp) · 字重") {
        styles.forEachIndexed { index, (label, style) ->
            if (index > 0) HorizontalDivider(Modifier.padding(vertical = RowPadding))
            val height = if (style.lineHeight.isSpecified) style.lineHeight.value.toInt().toString() else "默认"
            val weight = when (val w = style.fontWeight) {
                null, FontWeight.Normal -> "常规"
                FontWeight.SemiBold -> "半粗体"
                FontWeight.Bold -> "粗体"
                else -> w.weight.toString()
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, Modifier.padding(end = Spacing.Sm.size), style = NoteTextStyle)
                Text("${style.fontSize.value.toInt()} / $height · $weight", style = NoteTextStyle)
            }
            Text("微光 Lumina 0123456789", Modifier.padding(top = Spacing.Xs.size), style = style)
        }
    }
}

@Composable
private fun ColorSamples() {
    ColorGroup("界面", listOf(
        "页面背景" to PageSurface, "弹层背景" to PanelSurface, "控件底色" to Soft, "输入框" to Quiet,
        "消息输入底色" to ComposerSurface, "消息输入描边" to ComposerOutline, "消息输入提示" to ComposerHint,
        "正文" to Ink, "次要文字" to Muted, "会话摘要" to SecondaryInk,
        "未选分支" to InactiveBranch, "拖动条" to SheetHandle, "错误" to MaterialTheme.colorScheme.error,
        "封面底色" to CoverBackground, "封面首字" to CoverInitial, "助手头像" to AssistantBackground
    ))
    val sources = listOf("世界书", "聊天历史", "角色设定", "用户设定", "示例对话", "本轮输入",
        "压缩指令", "文本片段", "会话场景", "回复格式")
    ColorGroup("提示词来源", sources.map { it to promptSourceColor(it) })
}

@Composable
private fun ColorGroup(title: String, colors: List<Pair<String, Color>>) {
    SampleGroup(title) {
        SampleGrid(colors) { (label, color) ->
            val hex = (color.toArgb() and 0xffffff).toString(16).padStart(6, '0').uppercase()
            Spacer(Modifier.size(TouchTarget).background(color, CircleShape)
                .border(StrokeWidth.Thin, Ink.copy(alpha = .08f), CircleShape))
            Text(label, Modifier.padding(top = Spacing.Sm.size), style = TypeScale.Label)
            Text("#$hex", style = NoteTextStyle)
        }
    }
}

@Composable
private fun ShapeSamples() {
    SampleGroup("圆角阶梯") {
        val radii = listOf("停止按钮" to StopRadius, "控件预览" to PreviewRadius, "小卡片" to CompactCardRadius,
            "网格卡片" to GridCardRadius, "设置面板" to PanelRadius, "资料封面" to CoverRadius,
            "分支节点" to BranchRadius, "角色封面" to RoleCoverRadius, "会话列表" to SessionRadius,
            "消息编辑" to EditorRadius, "弹出菜单" to PopupMenuRadius, "消息气泡" to MessageBubbleRadius,
            "消息输入" to ComposerRadius, "搜索框" to null)
        SampleGrid(radii) { (label, radius) ->
            val shape = if (radius == null) CircleShape else RoundedCornerShape(radius)
            Box(Modifier.fillMaxWidth().height(72.dp).background(Quiet, shape)
                .border(StrokeWidth.Thin, SheetHandle, shape), contentAlignment = Alignment.Center) {
                Text(radius?.label() ?: "胶囊", style = TypeScale.Label)
            }
            Text(label, Modifier.padding(top = Spacing.Sm.size), style = NoteTextStyle)
        }
    }
    SampleGroup("描边") {
        for ((label, width) in listOf("消息输入框" to ComposerBorder, "常规" to StrokeWidth.Thin, "选中" to StrokeWidth.Strong)) {
            SampleRow(label, width.label()) { Spacer(Modifier.size(64.dp, width).background(Ink)) }
        }
    }
    SampleGroup("阴影") {
        val shape = RoundedCornerShape(ComposerRadius)
        Box(Modifier.padding(vertical = RowPadding).fillMaxWidth().height(ActionHeight)
            .shadow(ComposerElevation, shape, ambientColor = ComposerAmbientShadow, spotColor = ComposerSpotShadow)
            .background(ComposerSurface, shape).border(ComposerBorder, ComposerOutline, shape), contentAlignment = Alignment.Center) {
            Text("消息输入框 · ${ComposerElevation.label()}", style = TypeScale.Label)
        }
        Surface(Modifier.padding(vertical = RowPadding).width(PopupMenuMinWidth), shape = RoundedCornerShape(PopupMenuRadius),
            color = PanelSurface, shadowElevation = PopupMenuElevation) {
            Text("弹出菜单 · ${PopupMenuElevation.label()}", Modifier.padding(Spacing.Lg.size), style = TypeScale.Label)
        }
    }
    SampleGroup("不透明度") {
        for ((label, alpha) in listOf("禁用图标" to Opacity.DisabledIcon, "遮罩" to Opacity.Scrim, "禁用标签" to Opacity.DisabledTab)) {
            SampleRow(label, "${(alpha * 100).toInt()}%") {
                Spacer(Modifier.size(64.dp, 32.dp).background(Ink.copy(alpha = alpha), RoundedCornerShape(PreviewRadius)))
            }
        }
    }
}
