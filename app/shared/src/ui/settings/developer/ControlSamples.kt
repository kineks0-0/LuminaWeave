package io.github.kineks0_0.luminaweave.ui.settings.developer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.NumberSetting
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*

internal enum class SampleControl(val title: String, val component: String) {
    Button("主按钮", "Action"), Toggle("开关", "SwitchRow"),
    Search("搜索框", "SearchRow"), Link("设置行", "SettingsLink"),
    Tabs("分段标签", "SegmentedTabs"), Underline("下划线标签", "UnderlineTabs"),
    Check("复选框", "CheckRow"),
    Expand("展开收起", "Expandable"), Number("数字输入", "NumberSetting"),
    Slider("分档滑条", "StepSlider"),
    Popup("弹出菜单", "PopupMenu"), Menu("更多按钮", "MoreButton"), Option("面板选项", "PanelRow")
}

private val tabExamples = listOf("聊天" to AppIcons.Chat,
    "资料库" to AppIcons.Book, "设置" to AppIcons.Settings)
private val levels = listOf("低", "中", "高", "极高", "Max", "Ultra")
private val defaultLevels = levels.dropLast(1).toSet()
private val sliderOptions = listOf("无", "自动", "低", "中", "高", "极高")
private val speeds = listOf("慢", "正常", "快", "极快")

internal class ControlSamples {
    var clicks by mutableIntStateOf(0)
    var checked by mutableStateOf(true)
    var query by mutableStateOf("")
    var tab by mutableIntStateOf(0)
    val underlinePager = TabPagerState(PagerState { tabExamples.size })
    var check by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var count by mutableIntStateOf(5)
    var level by mutableIntStateOf(2)
    var speed by mutableIntStateOf(1)
    var selectedLevels by mutableStateOf(defaultLevels)
    var selected by mutableStateOf(false)
    val buttonText get() = if (clicks == 0) "确认" else "已点击 $clicks 次"
}

@Composable
internal fun ControlList(samples: ControlSamples) {
    for (control in SampleControl.entries) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(control.title, style = SectionTextStyle)
            Text(control.component, style = NoteTextStyle)
        }
        ControlExample(control, samples)
    }
}

@Composable
internal fun ControlExample(control: SampleControl, samples: ControlSamples) {
    when (control) {
        SampleControl.Button -> {
            Action(samples.buttonText) { samples.clicks++ }
            FlowRow(Modifier.fillMaxWidth().padding(top = Spacing.Sm.size),
                horizontalArrangement = Arrangement.spacedBy(Spacing.Sm.size),
                itemVerticalAlignment = Alignment.CenterVertically) {
                PrimaryButton({ samples.clicks++ }, contentPadding = PaddingValues(horizontal = RowPadding)) {
                    Glyph(AppIcons.Plus, size = IconSizes.Small, tint = OnInk)
                    Text("添加")
                }
                PrimaryButton({}, enabled = false) { Text("禁用") }
                TextButton({ samples.clicks = 0 }) { Text("重置") }
            }
        }
        SampleControl.Toggle -> SwitchRow("示例开关", samples.checked) { samples.checked = it }
        SampleControl.Search -> SearchRow("搜索", samples.query, { samples.query = it })
        SampleControl.Link -> {
            var open by remember { mutableStateOf(false) }
            SettingsLink("设置项", "示例") { open = true }
            if (open) {
                AlertDialog(onDismissRequest = { open = false }, title = { Text("设置项") },
                    text = { Text("当前值为「示例」") },
                    confirmButton = { TextButton({ open = false }) { Text("关闭") } })
            }
        }
        SampleControl.Tabs -> SegmentedTabs(samples.tab, 2f) {
            SegmentTab("列表", samples.tab == 0) { samples.tab = 0 }
            SegmentTab("网格", samples.tab == 1) { samples.tab = 1 }
        }
        SampleControl.Underline -> {
            UnderlineTabs(tabExamples.map { it.first }, samples.underlinePager)
            TabPager(samples.underlinePager, Modifier.fillMaxWidth().height(ToolbarHeight)
                .background(Quiet, RoundedCornerShape(PreviewRadius))) { index ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Glyph(tabExamples[index].second, tabExamples[index].first)
                }
            }
        }
        SampleControl.Check -> CheckRow("示例选项", samples.check) { samples.check = it }
        SampleControl.Expand -> {
            Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight).clickable { samples.expanded = !samples.expanded },
                verticalAlignment = Alignment.CenterVertically) {
                Text("动效时长", Modifier.weight(1f), style = RowTextStyle)
                DisclosureArrow(samples.expanded)
            }
            Expandable(samples.expanded) {
                Text("按压 ${PressMillis} ms · 反馈 ${FeedbackMillis} ms · 过渡 ${TransitionMillis} ms",
                    Modifier.padding(bottom = RowPadding), style = NoteTextStyle)
            }
        }
        SampleControl.Number -> NumberSetting("显示数量", samples.count, 1) { samples.count = it }
        SampleControl.Slider -> {
            Text("思考强度 · ${sliderOptions[samples.level]}", style = RowTextStyle)
            StepSlider("思考强度", sliderOptions, samples.level) { samples.level = it }
            Text("速度 · ${speeds[samples.speed]}", Modifier.padding(top = RowPadding), style = RowTextStyle)
            StepSlider("速度", speeds, samples.speed) { samples.speed = it }
        }
        SampleControl.Popup -> MenuSetting("可用推理强度", "已选择 ${samples.selectedLevels.size} 项") {
            ActionItem("使用默认设置") { samples.selectedLevels = defaultLevels }
            for (level in levels) {
                Toggle(level, level in samples.selectedLevels) { checked ->
                    samples.selectedLevels = if (checked) samples.selectedLevels + level else samples.selectedLevels - level
                }
            }
        }
        SampleControl.Menu -> {
            var open by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("点击次数 · ${samples.clicks}", Modifier.weight(1f), style = RowTextStyle)
                Box {
                    MoreButton("更多操作") { open = true }
                    PopupMenu(open, { open = false }, overIcon = true) {
                        ActionItem("增加一次", AppIcons.Plus) { samples.clicks++ }
                        ActionItem("减少一次", AppIcons.Minus, enabled = samples.clicks > 0) { samples.clicks-- }
                        Divider()
                        ActionItem("重置点击次数", AppIcons.Delete, destructive = true) { samples.clicks = 0 }
                    }
                }
            }
        }
        SampleControl.Option -> PanelRow(AppIcons.Book, "世界书", selected = samples.selected) {
            samples.selected = !samples.selected
        }
    }
}

@Composable
internal fun ControlGrid(samples: ControlSamples, open: (SampleControl) -> Unit) {
    val shape = RoundedCornerShape(GridCardRadius)
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(GridGap)) {
        for (row in SampleControl.entries.chunked(2)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(GridGap)) {
                for (control in row) {
                    Column(Modifier.weight(1f).fillMaxHeight().clip(shape).border(StrokeWidth.Thin, Soft, shape)
                        .clickable(role = Role.Button) { open(control) }.padding(10.dp)) {
                        Box(Modifier.fillMaxWidth().height(88.dp).background(Quiet, RoundedCornerShape(PreviewRadius)),
                            contentAlignment = Alignment.Center) {
                            ControlPreview(control, samples)
                        }
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(control.title, Modifier.weight(1f), style = RowTextStyle)
                            Glyph(AppIcons.ChevronRight, size = IconSizes.Compact, tint = Muted)
                        }
                        Text(control.component, style = NoteTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ControlPreview(control: SampleControl, samples: ControlSamples) {
    when (control) {
        SampleControl.Button -> Text(samples.buttonText, Modifier.background(Ink, CircleShape)
            .padding(horizontal = 12.dp, vertical = 8.dp), style = NoteTextStyle,
            color = MaterialTheme.colorScheme.onPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        SampleControl.Toggle -> SwitchIndicator(samples.checked)
        SampleControl.Search -> Row(Modifier.padding(horizontal = 8.dp).fillMaxWidth()
            .background(Soft, CircleShape).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(AppIcons.Search, size = IconSizes.Small, tint = Muted)
            Text(samples.query.ifEmpty { "搜索" }, Modifier.padding(start = 6.dp), style = NoteTextStyle,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        SampleControl.Link -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("设置", style = SectionTextStyle, color = Ink)
            Glyph(AppIcons.ChevronRight, size = IconSizes.Small)
        }
        SampleControl.Tabs -> Row(Modifier.padding(horizontal = 8.dp).background(Soft, CircleShape)
            .padding(3.dp).selectionPill(samples.tab, 2f, PageSurface)) {
            for (icon in listOf(AppIcons.List, AppIcons.Grid)) {
                Box(Modifier.weight(1f).height(32.dp), contentAlignment = Alignment.Center) { Glyph(icon, size = IconSizes.Small) }
            }
        }
        SampleControl.Underline -> Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Md.size)) {
            tabExamples.forEachIndexed { index, (_, icon) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(icon, size = IconSizes.Small)
                    Spacer(Modifier.padding(top = Spacing.Xs.size).size(18.dp, 3.dp)
                        .background(if (index == samples.underlinePager.currentPage) Ink else Quiet, CircleShape))
                }
            }
        }
        SampleControl.Check -> CheckIndicator(samples.check)
        SampleControl.Expand -> DisclosureArrow(samples.expanded, size = 24)
        SampleControl.Number -> Text("${samples.count} 条", style = RowTextStyle)
        SampleControl.Slider -> StepTrack(sliderOptions.size, samples.level,
            Modifier.fillMaxWidth().padding(horizontal = Spacing.Sm.size).height(22.dp))
        SampleControl.Popup -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("已选 ${samples.selectedLevels.size} 项", style = TypeScale.Label)
            MenuArrow(false)
        }
        SampleControl.Menu -> Glyph(AppIcons.More, tint = Muted)
        SampleControl.Option -> Glyph(if (samples.selected) AppIcons.Check else AppIcons.Book)
    }
}
