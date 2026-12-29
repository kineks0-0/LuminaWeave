package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ImageRatio
import io.github.kineks0_0.luminaweave.domain.plugin.ArtPluginId
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.settings.model.ConfiguredModels
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.prompt.PromptText
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.preset.LibraryEditor
import io.github.kineks0_0.luminaweave.ui.settings.preset.PromptTextRow
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

// 内容到顶后，下拉距离只传一半给抽屉，松手时按距离决定是否关闭。
@OptIn(ExperimentalMaterial3Api::class)
private class GenerationDrag(private val sheet: SheetState, private val threshold: Float) : NestedScrollConnection {
    private var start: Float? = null

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
        if (start == null) start = sheet.requireOffset()
        return Offset(0f, available.y / 2)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val origin = start ?: return Velocity.Zero
        start = null
        if (sheet.requireOffset() - origin >= threshold) sheet.hide()
        return Velocity(0f, available.y)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtSheet(title: String, close: () -> Unit, generation: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val drag = if (generation) {
        val threshold = with(LocalDensity.current) { ActionHeight.toPx() }
        Modifier.nestedScroll(remember(sheet, threshold) { GenerationDrag(sheet, threshold) })
    } else Modifier
    PanelSheet(onDismissRequest = close, sheetState = sheet, dragHandle = {
        if (generation) Box(drag.fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            BottomSheetDefaults.DragHandle()
        } else BottomSheetDefaults.DragHandle()
    }) {
        Column(drag.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageInset)
            .padding(bottom = 24.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = PanelTitleStyle)
                TextButton(close) { Text("关闭") }
            }
            content()
        }
    }
}

@Composable
internal fun ArtDetail(
    title: String, close: () -> Unit, generation: Boolean = false, content: @Composable ColumnScope.() -> Unit
) {
    if (inSheetPages) SheetDetail(title, close) {
        Column(Modifier.fillMaxWidth().imePadding(), verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size), content = content)
    } else ArtSheet(title, close, generation, content)
}

@Composable
internal fun RatioSetting(ratio: ImageRatio, display: Boolean = false, change: (ImageRatio) -> Unit) {
    fun label(value: ImageRatio) = if (display && value == ImageRatio.Auto) "原图比例" else value.label
    MenuSetting(if (display) "显示比例" else "图片比例", label(ratio)) {
        for (option in ImageRatio.entries) Option(label(option), option == ratio) { change(option) }
    }
}

internal val AppState.illustrationSettings get() = plugins.native.storage(ArtPluginId)
internal val AppState.fitArtHeight get() = illustrationSettings.get("fit") == "height"
internal val AppState.artDisplayRatio get() = ImageRatio.read(illustrationSettings.get("displayRatio"))

@Composable
internal fun IllustrationFit(state: AppState) {
    val height = state.fitArtHeight
    MenuSetting("插图显示", if (height) "适应高度" else "适应宽度") {
        Option("适应宽度", !height) { state.illustrationSettings.put("fit", "width") }
        Option("适应高度", height) { state.illustrationSettings.put("fit", "height") }
    }
    RatioSetting(state.artDisplayRatio, display = true) { state.illustrationSettings.put("displayRatio", it.name) }
}

@Composable
internal fun ImageServiceLink(state: AppState, withImages: Boolean? = null) {
    val library = state.library
    val current = library.imageModel
    var show by remember { mutableStateOf(false) }
    SettingsLink("生图模型", library.modelLabel(current?.id) ?: "尚未配置") { show = true }
    if (withImages == false && current != null && !current.modalities.draw) {
        Text("当前模型仅支持编辑，请添加图片或更换模型", color = MaterialTheme.colorScheme.error)
    }
    if (!show) return
    ArtSheet("选择生图模型", { show = false }) {
        val eligible: (ChatModel) -> Boolean = { it.modalities.supportsImage() }
        ConfiguredModels(library, current?.id, accepts = eligible) { _, model ->
            state.selectImageModel(model.id)
            show = false
        }
        if (library.configs.values.none(eligible)) {
            Text("需要支持图片输出的模型", style = NoteTextStyle)
        }
        SettingsLink("模型服务") {
            show = false
            state.openServices(current?.serviceId ?: library.services.keys.firstOrNull())
        }
    }
}

@Composable
internal fun ArtPromptPicker(state: AppState, group: ArtGroup, change: (ArtGroup) -> Unit) {
    val library = state.library
    var show by remember { mutableStateOf(false) }
    val entry = group.entry(library)
    SettingsLink("绘画提示词", if (group.text.isEmpty()) "默认" else entry?.title ?: "请重新选择") { show = true }
    if (!show) return
    var source by remember { mutableStateOf(library.presets.find { it.id == group.preset } ?: library.preset(0)) }
    val settings = library.settingsFor(source)
    var editing by remember { mutableStateOf<PromptText?>(null) }
    fun select(text: PromptText?) {
        change(group.copy(preset = if (text == null) "" else source.id, text = text?.id.orEmpty()))
        show = false
    }
    val choices: @Composable ColumnScope.() -> Unit = {
        MenuSetting("提示词库", source.title) {
            for (preset in library.presets) Option(preset.title, preset == source) { source = preset }
        }
        Row {
            TextButton({ editing = PromptText("", "") }) { Text("新建提示词") }
            TextButton({ editing = PromptText("绘画提示词", DefaultArtPrompt) }) { Text("复制默认指令") }
        }
        PromptTextRow("默认", DefaultArtPrompt, edit = null) {
            TextButton({ select(null) }) { Text("选用") }
        }
        for (text in settings.texts) key(text.id) {
            HorizontalDivider()
            PromptTextRow(text.title, text.text, edit = { editing = text }) {
                TextButton({ editing = PromptText(text.title + " 副本", text.text) }) { Text("复制") }
                TextButton({ select(text) }) { Text("选用") }
            }
        }
    }
    val editor: @Composable () -> Unit = {
        editing?.let { item ->
            LibraryEditor(settings, item, { editing = null }, state.art.uses(source.id, item.id)) { next ->
                state.updatePreset(source, next)
                editing = null
                if (settings.texts.none { it.id == item.id }) select(next.texts.find { it.id == item.id })
            }
        }
    }
    if (inSheetPages) SheetPopup("绘画提示词", { show = false }) {
        choices()
        editor()
    } else {
        ArtSheet("绘画提示词", { show = false }, content = choices)
        editor()
    }
}

@Composable
internal fun CountField(value: Int, label: String, max: Int = MaxImageBatch, change: (Int) -> Unit) {
    AppTextField(if (value == 0) "" else value.toString(), { input ->
        if (input.isEmpty()) change(0) else input.toIntOrNull()?.takeIf { it > 0 }?.let(change)
    }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = value > max,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
    if (value > max) Text("每批最多生成 $max 张图", color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun ArtGroups(state: AppState, plugin: PluginPackage, session: Boolean) {
    val art = state.art
    val groups = art.groups
    var show by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(-1) }
    val scope = rememberCoroutineScope()
    val chat = if (session) state.current else null
    if (chat != null) {
        val target = chat.illustrationTarget()
        var drawing by remember(chat, chat.active) { mutableStateOf<ChatMessage?>(null) }
        OutlinedButton({ drawing = target }, enabled = target != null) {
            Glyph(AppIcons.Camera, size = IconSizes.Small, tint = LocalContentColor.current)
            Spacer(Modifier.width(IconGap))
            Text("生成插图")
        }
        drawing?.let { message ->
            ArtEditor(state, chat.role, "生成插图", art.refs(chat.role.id).selected(chat.role), message,
                close = { drawing = null })
        }
        val automatic = state.plugins.active(plugin, chat)
        var confirm by remember { mutableStateOf(false) }
        fun enable(value: Boolean) {
            scope.launch { state.plugins.setOverride(plugin, chat, value) }
        }
        SwitchRow("自动插图", automatic) { if (it) confirm = true else enable(false) }
        val imageModel = state.library.imageModel
        val maximum = groups.filter { it.enabled }.sumOf { it.count.toLong() }.coerceAtMost(MaxReplyImages.toLong())
        if (confirm) PanelDialog({ confirm = false }, { Text("开启自动插图？") }, text = {
            Text("每次回复最多生成 $maximum 张图。判断和绘画提示词请求可能包含角色描述、回复和所选快照，${state.library.modelLabel(imageModel?.id) ?: "生图服务"} 将收到绘画提示词与所选参考图，可能产生费用。")
        }, confirmButton = {
            TextButton({ enable(true); confirm = false }, enabled = maximum > 0 && imageModel != null) { Text("开启") }
        }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
    IllustrationFit(state)
    SettingsLink("插图分组", "${groups.count { it.enabled }} 组启用") { show = true }
    if (!show) return
    ArtDetail("插图分组", { show = false }) {
        ImageServiceLink(state)
        for ((i, group) in groups.withIndex()) {
            HorizontalDivider()
            SettingsLink(group.name, when {
                !group.enabled -> "已关闭"
                group.instruction(state.library) == null -> "提示词缺失"
                else -> "${group.count} 张 · " + if (group.snapshot) "主组合快照" else "本轮回复"
            }) { index = i }
        }
        OutlinedButton({ index = groups.size }, Modifier.fillMaxWidth()) { Text("添加分组") }
    }
    if (index < 0) return
    var group by remember(index) { mutableStateOf(groups.getOrNull(index) ?: ArtGroup()) }
    var style by remember(index) { mutableStateOf(StyleChoice(group.style)) }
    var byFloor by remember(index) { mutableStateOf(group.interval > 0) }
    ArtDetail(if (index < groups.size) "编辑分组" else "添加分组", { index = -1 }) {
        AppTextField(group.name, { group = group.copy(name = it) }, Modifier.fillMaxWidth(),
            label = { Text("分组名称") }, singleLine = true)
        SwitchRow("启用分组", group.enabled) { group = group.copy(enabled = it) }
        SegmentedTabs(if (group.all) 1 else 0, 2f) {
            SegmentTab("满足任一条件", !group.all) { group = group.copy(all = false) }
            SegmentTab("满足全部条件", group.all) { group = group.copy(all = true) }
        }
        SwitchRow("绘图标签", group.tag) { group = group.copy(tag = it) }
        SwitchRow("按楼层生成", byFloor) { byFloor = it; group = group.copy(interval = if (it) 5 else 0) }
        if (byFloor) CountField(group.interval, "每隔几条角色回复", Int.MAX_VALUE) { group = group.copy(interval = it) }
        SwitchRow("AI 判断", group.judge) { group = group.copy(judge = it) }
        HorizontalDivider()
        CountField(group.count, "生成数量") { group = group.copy(count = it) }
        RatioSetting(group.ratio) { group = group.copy(ratio = it) }
        ArtPromptPicker(state, group) { group = it }
        StyleSetting(state, style, emptyList(), chat?.role?.let { art.refs(it.id).available(it) }.orEmpty(), group = true) {
            style = it
            group = group.copy(style = it.text)
        }
        SwitchRow("复用主组合快照", group.snapshot) { group = group.copy(snapshot = it) }
        val valid = group.name.isNotBlank() && group.count in 1..MaxImageBatch && (!byFloor || group.interval > 0) &&
            (!group.enabled || ((byFloor || group.tag || group.judge) && group.instruction(state.library) != null))
        Row {
            if (index < groups.size) TextButton({
                art.setRules(groups.filterIndexed { n, _ -> n != index })
                index = -1
            }) { Text("删除分组", color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.weight(1f))
            Button({
                art.setRules(groups.toMutableList().apply { if (index == size) add(group) else set(index, group) })
                index = -1
            }, enabled = valid) { Text("保存") }
        }
    }
}
