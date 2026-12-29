package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.Appearance
import io.github.kineks0_0.luminaweave.app.TavernPanelLayout
import io.github.kineks0_0.luminaweave.app.UiScaleSteps
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.library.PredictionTiming
import io.github.kineks0_0.luminaweave.domain.library.TaskModel
import io.github.kineks0_0.luminaweave.domain.prompt.PresetModule
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.llm.TokenUnit
import io.github.kineks0_0.luminaweave.domain.plugin.DefaultPageHeight
import io.github.kineks0_0.luminaweave.domain.plugin.WebDependency
import io.github.kineks0_0.luminaweave.domain.plugin.WebRestore
import io.github.kineks0_0.luminaweave.domain.plugin.WebPreset
import io.github.kineks0_0.luminaweave.domain.plugin.WebPerformance
import io.github.kineks0_0.luminaweave.ui.art.ImageServiceLink
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.plugins.supportsWebPanels
import io.github.kineks0_0.luminaweave.ui.settings.model.ConfiguredModels
import io.github.kineks0_0.luminaweave.ui.settings.model.TokenResourceSettings
import io.github.kineks0_0.luminaweave.ui.settings.model.modelGroups
import io.github.kineks0_0.luminaweave.ui.settings.preset.NumberSetting
import io.github.kineks0_0.luminaweave.ui.settings.storage.DataTransfer
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.flow.drop
import org.jetbrains.compose.resources.DrawableResource

@Composable
internal fun Settings(state: AppState, scroll: ScrollState = rememberScrollState()) {
    Column(Modifier.padding(horizontal = PageInset)) {
        if (!state.showNav) Heading(state, Tab.Settings)
        SettingsItems(state, scroll)
    }
}

@Composable
private fun SettingsItems(state: AppState, scroll: ScrollState) {
    val library = state.library
    val groups = library.modelGroups().sortedBy { it.service != null }
    Column(Modifier.verticalScroll(scroll)) {
        if (state.showNav) Heading(state, Tab.Settings)
        ModelSetting(state, "聊天模型", library.defaultModel, Panel.Model)
        TaskModels(state, TaskModel.Fast)
        TaskModels(state, TaskModel.Decision)
        ImageServiceLink(state)
        SettingsLink("输入预测", if (library.predictReply || library.predictSuffix) "已启用" else "未启用") {
            state.panel = Panel.Prediction
        }
        HorizontalDivider()
        SettingsSection("模型服务") {
            if (groups.isNotEmpty()) IconButton({ state.openServices() }, Modifier.offset(x = ActionInset)) {
                Glyph(AppIcons.Plus, "添加模型服务")
            }
        }
        if (groups.isEmpty()) {
            PrimaryButton({ state.openServices() }, Modifier.heightIn(min = ItemHeight)) {
                Glyph(AppIcons.Plus, tint = LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text("添加模型服务", style = RowTextStyle)
            }
        }
        for (group in groups) {
            SettingsLink(group.name, "${group.models.size} 个模型", group.icon) {
                state.openServices(group.id)
            }
        }
        Row(Modifier.fillMaxWidth().clickable(enabled = !state.updatingCatalog, onClick = state::refreshCatalog)
            .heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
            Text("更新模型资料", Modifier.weight(1f), style = RowTextStyle)
            Text(if (state.updatingCatalog) "更新中…" else state.catalogStatus, style = NoteTextStyle)
            Spacer(Modifier.width(IconGap))
            Glyph(AppIcons.Retry, size = IconSizes.Medium)
        }
        TokenResourceSettings()
        HorizontalDivider()
        StepperSetting("自动重试次数", library.retries.toString(), library.retries > 0) { delta ->
            state.retryCount(library.retries + delta)
        }
        Text("网络中断前服务可能已收到请求，重试可能重复计费。", style = NoteTextStyle)
        HorizontalDivider(Modifier.padding(top = 12.dp))
        SettingsLink("提示词预设", library.preset(0).title, AppIcons.Sliders) { state.panel = Panel.Preset }
        SettingsLink("世界书", "扫描 ${library.scanDepth} 条", AppIcons.Book) { state.panel = Panel.Books }
        HorizontalDivider()
        SettingsSection("应用偏好")
        SettingsLink("外观与显示") { state.panel = Panel.Display }
        var showTavern by remember { mutableStateOf(false) }
        SettingsLink("酒馆兼容", if (state.plugins.tavernEnabled) "已启用" else "未启用") { showTavern = true }
        if (showTavern) CardSheet("酒馆兼容", { showTavern = false }) { TavernSettings(state) }
        SettingsLink("开发者选项", if (state.developerMode) "已启用" else "未启用") { state.panel = Panel.DeveloperOptions }
        HorizontalDivider()
        SettingsSection("数据管理")
        SettingsLink("储存管理") { state.panel = Panel.Storage }
        DataTransfer(state)
        HorizontalDivider()
        SettingsLink("关于") { state.panel = Panel.About }
    }
}

@Composable
private fun PredictionNotice(state: AppState, module: PresetModule) {
    val preset = state.currentOrNull?.preset ?: state.library.preset(0)
    val settings = state.library.settingsFor(preset)
    val blocks = settings.order(module)
    if (blocks.any { it.enabled && it.text.isNotBlank() }) return
    val canEnable = blocks.any { it.text.isNotBlank() }
    Surface(shape = RoundedCornerShape(CompactCardRadius), color = MaterialTheme.colorScheme.primary.copy(alpha = .09f)) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
            Text(if (canEnable) "「${preset.title}」预设的${module.label}提示词已全部停用。"
                else "「${preset.title}」预设尚未配置${module.label}提示词。", style = SectionTextStyle)
            Row {
                if (canEnable) TextButton({
                    state.updatePreset(preset, settings.withBlocks(blocks.map { it.copy(enabled = true) }, module))
                }) { Text("启用提示词") }
                TextButton({ state.updatePreset(preset, settings.restorePrediction(module)) }) { Text("恢复默认") }
            }
        }
    }
}

@Composable
internal fun PredictionSettings(state: AppState) {
    val library = state.library
    PanelTitle("输入预测")
    ModelSetting(state, "预测模型", library.predictionModel, Panel.PredictionModel)
    HorizontalDivider()
    SwitchRow("空框预测 · 单空格填入", library.predictReply, state::predictReply)
    if (library.predictReply) {
        PredictionNotice(state, PresetModule.Reply)
        MenuSetting("空框发送", if (library.sendCandidate) "发送候选" else "继续") {
            Option("发送候选", library.sendCandidate) { state.changeSendCandidate(true) }
            Option("继续", !library.sendCandidate) { state.changeSendCandidate(false) }
        }
        MenuSetting("空框请求时机", library.predictionTiming.label) {
            for (timing in PredictionTiming.entries) Option(timing.label, timing == library.predictionTiming) {
                state.changePredictionTiming(timing)
            }
        }
    }
    SwitchRow("输入后预测 · 双空格补全", library.predictSuffix, state::predictSuffix)
    if (library.predictSuffix) {
        PredictionNotice(state, PresetModule.Suffix)
        NumberSetting("停顿时间", library.predictionDelay, 0, "毫秒", state::predictionDelay)
    }
    Text("预测会额外调用模型，输入后预测会将未发送的草稿提交给模型。", style = NoteTextStyle)
}

@Composable
internal fun DisplayPage(state: AppState) {
    val library = state.library
    val mine = state.styles.type(true).size
    val reply = state.styles.type(false).size
    DetailPage("外观与显示", { state.panel = null }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = GroupSpacing)) {
            SettingsHeading("主题与样式")
            MenuSetting("明暗模式", state.appearance.label) {
                for (mode in Appearance.entries) {
                    Option(mode.label, mode == state.appearance) { state.changeAppearance(mode) }
                }
            }
            SettingsLink("自定义配色", trailing = {
                val colors = LocalStyles.current
                Row(Modifier.padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (color in listOf(colors.page, colors.selection, colors.button, colors.send).distinct()) {
                        Spacer(Modifier.size(18.dp).background(color, CircleShape)
                            .border(1.dp, Ink.copy(alpha = .16f), CircleShape))
                    }
                }
            }) { state.panel = Panel.Colors }
            SettingsLink("聊天外观", if (mine == reply) "字号 $mine sp" else "我 $mine · AI $reply sp") {
                state.panel = Panel.ChatStyle
            }
            LauncherIconSetting()

            HorizontalDivider()
            SettingsHeading("通用显示")
            ScaleSettings(state)
            NavSwitch(state)
            MenuSetting("Token 单位", library.tokenUnit.name) {
                for (unit in TokenUnit.entries) {
                    Option(unit.name, unit == library.tokenUnit) { state.changeTokenUnit(unit) }
                }
            }

            HorizontalDivider()
            SettingsHeading("聊天界面")
            SettingsLink("发送动画", state.sendAnimation.label) { state.panel = Panel.SendPreview }
            SettingsLink("流式输出", state.streamingAnimation.label) { state.panel = Panel.StreamingPreview }
            SwitchRow("显示角色名称", state.showChatRole, state::changeShowChatRole)
            SwitchRow("显示模型名称", state.showChatModel, state::changeShowChatModel)
            SwitchRow("自动加载 Markdown 图片", state.markdownImages, state::changeMarkdownImages)

            HorizontalDivider()
            SettingsHeading("输入框")
            SwitchRow("紧凑布局", state.compactComposer, state::changeCompactComposer)
            SwitchRow("显示会话选项按钮", state.showComposerOptions, state::changeShowComposerOptions)
        }
    }
}

@Composable
internal fun SettingsHeading(title: String) {
    Text(title, Modifier.semantics { heading() }.padding(top = 14.dp, bottom = 6.dp),
        style = SectionTextStyle, fontWeight = Title)
}

@Composable
internal fun DeveloperOptionsPage(state: AppState) {
    DetailPage("开发者选项", { state.panel = null }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = GroupSpacing)) {
            SwitchRow("开发者模式", state.developerMode, state::changeDeveloperMode)
            Expandable(state.developerMode) {
                SettingsLink("模型请求") { state.panel = Panel.ModelRequests }
                val inMs = state.library.requestTimeInMs
                MenuSetting("请求详情时间单位", if (inMs) "ms" else "s") {
                    Option("秒（s）", !inMs) { state.changeRequestTimeInMs(false) }
                    Option("毫秒（ms）", inMs) { state.changeRequestTimeInMs(true) }
                }
                if (supportsWebPanels) {
                    val web = state.webPreferences
                    SwitchRow("显示网页性能信息", web.monitor) { state.changeWebPreferences(web.copy(monitor = it)) }
                    if (web.monitor) {
                        MenuSetting("悬浮窗", if (web.expanded) "详细" else "精简") {
                            Option("精简", !web.expanded) { state.changeWebPreferences(web.copy(expanded = false)) }
                            Option("详细", web.expanded) { state.changeWebPreferences(web.copy(expanded = true)) }
                        }
                    }
                    MenuSetting("性能刷新间隔", "${web.interval} ms") {
                        for (ms in listOf(500, 1000, 2000)) Option("$ms ms", ms == web.interval) {
                            state.changeWebPreferences(web.copy(interval = ms))
                        }
                    }
                }
                SettingsLink("日志查看器") { state.panel = Panel.PluginLog }
                SettingsLink("设计系统") { state.panel = Panel.DesignSystem }
            }
        }
    }
}

@Composable
internal expect fun LauncherIconSetting()

@Composable
internal expect fun LauncherIconSamples()

@Composable
internal fun MvuLayoutSetting(state: AppState) {
    MenuSetting("MVU 面板布局", state.tavernPanelLayout.label) {
        for (layout in TavernPanelLayout.entries) Option(layout.label, layout == state.tavernPanelLayout) {
            state.changeTavernPanelLayout(layout)
        }
    }
}

@Composable
internal fun TavernSettings(state: AppState) {
    SwitchRow("启用酒馆兼容", state.plugins.tavernEnabled, state.plugins::enableTavern)
    MvuLayoutSetting(state)
    if (supportsWebPanels) {
        MenuSetting("酒馆网页显示", if (state.inlinePages) "对话内显示" else "按钮打开") {
            Option("按钮打开", !state.inlinePages) { state.changeInlinePages(false) }
            Option("对话内显示", state.inlinePages) { state.changeInlinePages(true) }
        }
        if (state.inlinePages) PageHeightSetting(state)
        val web = state.webPreferences
        var dependencies by remember { mutableStateOf(false) }
        var performance by remember { mutableStateOf(false) }
        SettingsLink("网页依赖", "${web.dependencies.size}/${WebDependency.entries.size}") { dependencies = true }
        SettingsLink("网页性能", web.performance.label) { performance = true }
        if (dependencies) SheetDetail("网页依赖", { dependencies = false }) {
            for (lib in WebDependency.entries) SwitchRow(lib.label, lib in web.dependencies) { enabled ->
                state.changeWebPreferences(web.copy(dependencies = if (enabled) web.dependencies + lib else web.dependencies - lib))
            }
            Text("关闭依赖可能影响网页样式、脚本或变量更新。", style = NoteTextStyle)
        }
        if (performance) SheetDetail("网页性能", { performance = false }) { WebPerformanceSettings(state) }
        SwitchRow("限制酒馆网页访问对话", !state.plugins.tavernHelper) { state.plugins.enableTavernHelper(!it) }
        SwitchRow("限制酒馆网页联网", state.restrictTavernNetwork, state::changeTavernNetworkRestriction)
    }
}

@Composable
private fun WebPerformanceSettings(state: AppState) {
    val web = state.webPreferences
    val options = web.performance
    fun update(value: WebPerformance) =
        state.changeWebPreferences(web.copy(performance = value))
    MenuSetting("性能模式", options.label) {
        for (mode in WebPreset.entries) Option(mode.label, mode.performance == options) { update(mode.performance) }
    }
    HorizontalDivider()
    SettingsSection("缓存与恢复")
    val preview = web.preview
    SwitchRow("视图缓存", preview.enabled) {
        state.changeWebPreferences(web.copy(preview = preview.copy(enabled = it)))
    }
    if (preview.enabled) {
        MenuSetting("快照上限", "${preview.capacity} 张") {
            for (limit in listOf(32, 64, 128, 256, 512)) Option("${limit} 张", preview.capacity == limit) {
                state.changeWebPreferences(web.copy(preview = preview.copy(capacity = limit)))
            }
        }
        SwitchRow("无快照时自动加载", preview.loadMissing) {
            state.changeWebPreferences(web.copy(preview = preview.copy(loadMissing = it)))
        }
        SwitchRow("自动恢复加载", preview.automatic) {
            state.changeWebPreferences(web.copy(preview = preview.copy(automatic = it)))
        }
        if (preview.automatic) {
            MenuSetting("恢复方式", preview.mode.label) {
                for (mode in WebRestore.entries) Option(mode.label, mode == preview.mode) {
                    state.changeWebPreferences(web.copy(preview = preview.copy(mode = mode)))
                }
            }
            if (preview.mode == WebRestore.Latest) {
                LatestPageCount("自动恢复数量", preview.latestLimit) {
                    state.changeWebPreferences(web.copy(preview = preview.copy(latestLimit = it)))
                }
            }
            if (preview.mode == WebRestore.Dwell) {
                StepperSetting("旧消息停留时间", "${preview.seconds} 秒", preview.seconds > 1, preview.seconds < 30) {
                    state.changeWebPreferences(web.copy(preview = preview.copy(seconds = preview.seconds + it)))
                }
            }
        }
        val (count, bytes) = state.tavern.frames.usage.value
        val size = if (bytes < 1048576) "${(bytes + 1023) / 1024} KB" else "${bytes * 10 / 1048576 / 10.0} MB"
        Text("快照 $count 张，图片占用 $size。关闭视图缓存将清除快照。", style = NoteTextStyle)
    }
    HorizontalDivider()
    SettingsSection("离屏保留")
    SwitchRow("保留最后一条消息的网页", web.keepLatest) {
        state.changeWebPreferences(web.copy(keepLatest = it))
    }
    if (web.keepLatest) {
        LatestPageCount("末条保留数量", web.keepLatestLimit) {
            state.changeWebPreferences(web.copy(keepLatestLimit = it))
        }
    }
    StepperSetting("普通保留数量", options.keep.toString(), options.keep > 0, options.keep < 30) {
        update(options.withLimit(options.keep + it))
    }
    if (options.keep > 0) {
        StepperSetting("离屏继续运行", options.running.toString(), options.running > 0, options.running < options.keep) {
            update(options.copy(running = options.running + it))
        }
    }
    if (options.keep > 0 || web.keepLatest) {
        SwitchRow("离屏脚本节流", options.throttle) { update(options.copy(throttle = it)) }
    }
    if (web.keepLatest) Text("末条单独保留的网页不占普通名额。", style = NoteTextStyle)
    HorizontalDivider()
    SettingsSection("加载与复用")
    StepperSetting("同时加载上限", if (options.maxLoads == 0) "不限" else "${options.maxLoads} 个",
        options.maxLoads > 0, options.maxLoads < 4) { update(options.copy(maxLoads = options.maxLoads + it)) }
    SwitchRow("主动预热", options.prewarm) { update(options.copy(prewarm = it)) }
    if (options.prewarm) {
        StepperSetting("预热数量", options.warm.toString(), options.warm > 0, options.warm < 3) {
            update(options.copy(warm = options.warm + it))
        }
    }
    if (options.keep > 0 && preview.canPreload) {
        StepperSetting("相邻预加载", options.preload.toString(), options.preload > 0, options.preload < minOf(options.keep, 2)) {
            update(options.copy(preload = options.preload + it))
        }
    }
    SwitchRow("跨网页复用实例", options.reuse) { update(options.copy(reuse = it)) }
    SwitchRow("滚动时延迟加载", options.defer) { update(options.copy(defer = it)) }
    SwitchRow("分帧加载", options.stagger) { update(options.copy(stagger = it)) }
    SwitchRow("高度过渡动画", options.animate) { update(options.copy(animate = it)) }
    if ((preview.canPreload && options.preload > 0) || options.running > 0) {
        Text("预加载和离屏运行会执行脚本并增加内存占用。", style = NoteTextStyle)
    }
}

@Composable
private fun LatestPageCount(label: String, limit: Int, change: (Int) -> Unit) {
    StepperSetting(label, if (limit == 0) "不限" else "最后 ${limit} 个", limit > 0, limit < 30) {
        change(limit + it)
    }
}

@Composable
private fun PageHeightSetting(state: AppState) {
    var editing by remember { mutableStateOf(false) }
    val height = state.pageHeight
    SettingsLink("网页高度", "${height.first}–${height.last} dp") { editing = true }
    if (!editing) return
    var lower by remember { mutableStateOf(height.first.toString()) }
    var upper by remember { mutableStateOf(height.last.toString()) }
    val min = lower.toIntOrNull() ?: 0
    val max = upper.toIntOrNull() ?: 0
    val close = { editing = false }
    val fields: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppTextField(lower, { if (it.length <= 4 && it.all(Char::isDigit)) lower = it },
                label = { Text("下限") }, suffix = { Text("dp") }, singleLine = true, isError = min < 1,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            AppTextField(upper, { if (it.length <= 4 && it.all(Char::isDigit)) upper = it },
                label = { Text("上限") }, suffix = { Text("dp") }, singleLine = true, isError = max < min,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            if (max in 1 until min) Text("上限不能小于下限", color = MaterialTheme.colorScheme.error)
            TextButton({
                lower = DefaultPageHeight.first.toString()
                upper = DefaultPageHeight.last.toString()
            }) { Text("恢复默认") }
        }
    }
    val done: @Composable () -> Unit = {
        TextButton({ state.changePageHeight(min..max); close() }, enabled = min in 1..max) { Text("完成") }
    }
    if (inSheetPages) SheetDetail("网页高度", close) {
        fields()
        done()
    } else PanelDialog(onDismissRequest = close, title = { Text("网页高度") }, text = fields,
        confirmButton = done, dismissButton = { TextButton(close) { Text("取消") } })
}

@Composable
private fun ScaleSettings(state: AppState) {
    val controls = remember { BringIntoViewRequester() }
    LaunchedEffect(state) {
        snapshotFlow { state.uiScalePercent to state.followSystemFontScale }.drop(1).collect {
            withFrameNanos { }
            controls.bringIntoView()
        }
    }
    Column(Modifier.bringIntoViewRequester(controls)) {
        val scale = state.uiScalePercent
        StepperSetting("整体缩放", "${scale / 100f}×", scale > UiScaleSteps.first, scale < UiScaleSteps.last) { delta ->
            state.changeUiScale(scale + delta * UiScaleSteps.step)
        }
        SwitchRow("跟随系统字体缩放", state.followSystemFontScale, state::changeFollowSystemFontScale)
    }
}

@Composable
private fun StepperSetting(
    label: String, value: String, canDecrease: Boolean, canIncrease: Boolean = true, adjust: (Int) -> Unit
) {
    Row(Modifier.heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = RowTextStyle)
        Row(Modifier.offset(x = ActionInset), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ adjust(-1) }, enabled = canDecrease) {
                Glyph(AppIcons.Minus, "减少$label", IconSizes.Medium, LocalContentColor.current)
            }
            Text(value, style = RowTextStyle)
            IconButton({ adjust(1) }, enabled = canIncrease) {
                Glyph(AppIcons.Plus, "增加$label", IconSizes.Medium, LocalContentColor.current)
            }
        }
    }
}

@Composable
internal fun SettingsSection(title: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = SectionTextStyle)
        action()
    }
}

@Composable
private fun ModelSetting(state: AppState, label: String, id: String?, panel: Panel) {
    BoxWithConstraints(Modifier.fillMaxWidth().clickable { state.panel = panel }) {
        // 按当前字号给标签和模型名留出空间，窄屏时两行共用同一个点击区。
        val stacked = maxWidth < with(LocalDensity.current) { 300.sp.toDp() }
        Column {
            if (stacked) Text(label, Modifier.padding(top = 8.dp), style = RowTextStyle)
            Row(Modifier.heightIn(min = ItemHeight).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!stacked) Text(label, Modifier.padding(end = IconGap), style = RowTextStyle)
                Box(Modifier.weight(1f).padding(end = 4.dp),
                    contentAlignment = if (stacked) Alignment.CenterStart else Alignment.CenterEnd) {
                    ModelValue(state.library, id, isChat = panel == Panel.Model)
                }
                Box(Modifier.size(IconSize), contentAlignment = Alignment.Center) {
                    Glyph(AppIcons.ChevronDown, size = IconSizes.Medium)
                }
            }
        }
    }
}

@Composable
private fun TaskModels(state: AppState, group: TaskModel) {
    val library = state.library
    var open by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<TaskModel?>(null) }
    fun follow(task: TaskModel) = when (task) {
        TaskModel.Fast, TaskModel.CardAgent -> "跟随聊天模型"
        TaskModel.ChatAgent -> "跟随快速模型"
        TaskModel.Decision -> "使用 LLM"
        else -> "跟随全局"
    }
    fun value(task: TaskModel) = library.name(library.models[task.slot]) ?: follow(task)
    SettingsLink(group.label, value(group)) { open = true }
    val task = picking
    if (task != null) CardSheet(task.label, { picking = null }) {
        val id = library.models[task.slot]
        PanelRow(AppIcons.Document, follow(task), selected = id == null) {
            state.selectTaskModel(task.slot, null)
            picking = null
        }
        ConfiguredModels(library, id, accepts = { library.supportsTask(task.slot, it.id) }) { _, model ->
            state.selectTaskModel(task.slot, model.id)
            picking = null
        }
    } else if (open) CardSheet(group.label, { open = false }) {
        SettingsLink("默认模型", value(group)) { picking = group }
        GroupDivider()
        if (group == TaskModel.Fast) {
            SettingsLink("记忆压缩", library.name(library.summaryModel) ?: "跟随全局") {
                open = false
                state.panel = Panel.SummaryModel
            }
            SettingsLink("记忆整理", library.name(library.organizationModel) ?: "跟随全局") {
                open = false
                state.panel = Panel.OrganizationModel
            }
        }
        for (entry in TaskModel.entries.filter { it.judge == group.judge && it != group }) {
            SettingsLink(entry.label, value(entry)) { picking = entry }
        }
    }
}

@Composable
private fun ModelValue(library: LibraryData, id: String?, isChat: Boolean) {
    if (id == null) {
        Text(if (isChat) "尚未配置" else "跟随快速模型", color = Muted, fontSize = ValueTextSize)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Glyph(library.modelIcon(id), tint = Color.Unspecified)
        Column(Modifier.padding(start = 8.dp)) {
            Text(library.name(id).orEmpty(), style = RowTextStyle, color = if (isChat) Color.Unspecified else Muted,
                fontWeight = if (isChat) Title else null, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (isChat) {
                val model = library.configs[id]
                val provider = if (id == demoModel.id) "本地" else library.services[model?.serviceId]?.name.orEmpty()
                Text(provider, style = NoteTextStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun GroupDivider() {
    HorizontalDivider(Modifier.padding(vertical = GroupSpacing / 2))
}

@Composable
internal fun SettingsLink(
    name: String, value: String = "", icon: DrawableResource? = null,
    trailing: @Composable (() -> Unit)? = null, click: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = ItemHeight).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Glyph(icon, tint = Color.Unspecified)
            Spacer(Modifier.width(IconGap))
        }
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.padding(end = 8.dp), style = RowTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (value.isNotEmpty()) Text(value, Modifier.widthIn(max = with(LocalDensity.current) { 164.sp.toDp() })
                .padding(end = 4.dp), color = Muted, fontSize = ValueTextSize, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
        Box(Modifier.size(IconSize), contentAlignment = Alignment.Center) { Glyph(AppIcons.ChevronRight, size = IconSizes.Medium) }
    }
}

@Composable
internal fun WorldBookSettings(state: AppState) {
    DetailPage("世界书", { state.panel = null }) {
        SwitchRow("允许聊天辅助查询世界书", state.library.allowAgentBooks, state::allowAgentBooks)
        NumberSetting("扫描深度", state.library.scanDepth, 0, change = state::updateScanDepth)
        Text("从本轮输入往前计数。设为 0 时，跟随全局的关键词条目不扫描对话。", style = NoteTextStyle)
        NumberSetting("递归扫描上限", state.library.recursionSteps, 0, "次", state::updateRecursion)
        NumberSetting("世界书预算", state.library.bookBudget, 0, "Token", state::updateBookBudget)
        Text("设为 0 时关闭递归或不限制预算。", style = NoteTextStyle)
    }
}
