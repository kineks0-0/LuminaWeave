package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.ModelDraft
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsHeading
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject

internal fun TokenUnit.contextSummary(capacity: Int, output: Int, estimated: Boolean): String {
    val label = if (estimated) "上下文约" else "上下文"
    return "$label ${format(capacity)} · 输出 ${format(output)}"
}

@Composable
internal fun ModelEditor(
    draft: ModelDraft?, source: ModelSource, existing: Set<String>, unit: TokenUnit,
    saveLabel: String, editExit: ModelEditExit? = null, save: (ModelDraft) -> Unit
) {
    val model = draft?.model
    val provider = source.service?.icon ?: chatCompletionsIcon
    var choosing by remember { mutableStateOf(false) }
    var modelId by remember {
        val suggested = source.service?.preset?.models?.firstOrNull { it.id !in existing }
        mutableStateOf(model?.modelId ?: suggested?.id.orEmpty())
    }
    var displayName by remember { mutableStateOf(draft?.displayName?.takeIf(String::isNotBlank)) }
    val id = modelId.trim()
    val automaticName = remember(id) { defaultModelName(id) }
    val duplicate = id in existing
    val initial = model?.takeIf { id == it.modelId }
    val info = remember(id, source.options) { source.options.details(id, initial?.modalities) }
    val selectTypes = !source.options.imagesOnly && !source.options.decisionsOnly
    var useLatest by remember(id) { mutableStateOf(false) }
    var editedTypes by remember(id) { mutableStateOf(initial?.modalities) }
    val types = when {
        selectTypes -> editedTypes ?: info.modalities
        editExit != null && initial != null && !useLatest -> initial.modalities
        else -> info.modalities
    }
    var capacity by remember(id) { mutableStateOf(initial?.capacity?.toString()) }
    var output by remember(id) { mutableStateOf(initial?.takeIf { draft.edited }?.maxOutput?.toString()) }
    var tokenizer by remember(id) { mutableStateOf(initial?.tokenizer) }
    var thinking by remember(id) { mutableStateOf(initial?.thinking) }
    var generation by remember(id) { mutableStateOf(initial?.generation ?: JsonObject(emptyMap())) }
    var editingGeneration by remember(id) { mutableStateOf(false) }
    val settings = thinking ?: info.initialThinking()
    val automatic = info.capacity ?: EstimatedCapacity
    val capacityText = capacity ?: automatic.toString()
    val total = capacityText.toIntOrNull() ?: 0
    val estimated = if (capacity == null) info.capacity == null else initial?.estimated == true && total == initial.capacity
    // 仅打开已有配置时，目录更新不应改写用户保存的限制。
    fun limit(saved: Int?, latest: Int?) = when {
        useLatest -> latest ?: saved
        editExit != null && initial != null -> saved
        else -> saved ?: latest
    }
    val maxInput = limit(initial?.maxInput, info.maxInput)
    val ceiling = limit(initial?.outputLimit, info.outputLimit)
    val recommended = recommendedOutput(total, ceiling)
    val outputText = output ?: recommended.toString()
    val reserved = outputText.toIntOrNull() ?: 0
    val withinCapacity = reserved in 1 until total
    val exceedsMax = ceiling != null && reserved > ceiling
    val valid = withinCapacity && !exceedsMax
    val idError = when {
        id.isEmpty() -> "请输入模型 ID"
        duplicate -> "该服务已添加此模型"
        else -> null
    }
    val budgetError = when {
        !types.chat -> null
        total < 2 -> "上下文容量须大于 1"
        exceedsMax -> "最大输出不能超过 ${unit.format(ceiling)}"
        !withinCapacity -> "最大输出须大于 0 且小于上下文容量"
        else -> null
    }
    val error = idError ?: budgetError
    val invalidField = remember { FocusRequester() }
    fun Modifier.target(invalid: Boolean) = if (invalid) focusRequester(invalidField) else this
    var expanded by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Glyph(provider, size = 20, tint = Color.Unspecified)
        Spacer(Modifier.width(IconGap))
        Text(source.service?.name.orEmpty(), Modifier.weight(1f), style = SectionTextStyle)
        TextButton({ choosing = true }, enabled = source.enabled) { Text("获取模型") }
    }
    if (choosing) ChooseModels(source, existing, listOf(id).filter { it.isNotEmpty() }, true, unit,
        { choosing = false }) {
        modelId = it.single()
        if (modelId == id && draft?.edited != true) editedTypes = null
        useLatest = true
        choosing = false
    }
    AppTextField(modelId, { modelId = it }, Modifier.fillMaxWidth().target(idError != null), singleLine = true,
        leadingIcon = { Glyph(modelIcon(id, provider), tint = Color.Unspecified) },
        label = { Text("模型 ID") }, isError = idError != null)
    if (idError != null) Text(idError, color = MaterialTheme.colorScheme.error)
    AppTextField(displayName ?: automaticName, { displayName = it }, Modifier.fillMaxWidth().onFocusChanged {
        if (!it.isFocused && displayName.isNullOrBlank()) displayName = null
    }, singleLine = true, label = { Text(if (displayName.isNullOrBlank()) "显示名称（自动）" else "显示名称") },
        placeholder = { Text("留空自动生成") })

    if (selectTypes || types.chat) {
        Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight).clickable { expanded = !expanded }
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = IconGap, top = Spacing.Xs.size, bottom = Spacing.Xs.size)) {
                Text("高级设置", style = RowTextStyle)
                if (!expanded && idError == null) {
                    if (budgetError != null) Text(budgetError, style = NoteTextStyle, color = MaterialTheme.colorScheme.error)
                    else Text(if (types.chat) unit.contextSummary(total, reserved, estimated) else types.label,
                        style = NoteTextStyle)
                }
            }
            DisclosureArrow(expanded)
        }
        Expandable(expanded) {
            if (types.chat) {
                SettingsHeading("上下文与输出")
                if (total > 1) OutputSlider(total, reserved, ceiling, maxInput, unit) { output = it.toString() }
                Row(Modifier.padding(top = Spacing.Sm.size), horizontalArrangement = Arrangement.spacedBy(RowPadding)) {
                    AppTextField(capacityText, { capacity = it.filter(Char::isDigit) },
                        Modifier.weight(1f).target(idError == null && total < 2), singleLine = true,
                        label = { Text("上下文容量") }, isError = total < 2,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    AppTextField(outputText, { output = it.filter(Char::isDigit) },
                        Modifier.weight(1f).target(idError == null && total >= 2 && !valid), singleLine = true,
                        label = { Text("最大输出") }, isError = !valid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val message = budgetError ?: when {
                        estimated -> "估算容量 ${unit.format(total)}"
                        else -> "推荐输出 ${unit.format(recommended)}"
                    }
                    Text(message, Modifier.weight(1f), style = NoteTextStyle, color = if (valid) Muted else MaterialTheme.colorScheme.error)
                    if (capacity != null && total != automatic) {
                        TextButton({ capacity = null; useLatest = true }) { Text("恢复自动") }
                    }
                    TextButton({ output = null; useLatest = true }, enabled = total > 1 && output != null) { Text("恢复推荐") }
                }
                if (id.isNotEmpty()) TokenizerField(id, tokenizer) { tokenizer = it }
            }
            if (selectTypes) {
                if (types.chat) HorizontalDivider(Modifier.padding(top = RowPadding))
                SettingsHeading("模型能力")
                ModalityRow("输入", types.input) { editedTypes = types.copy(input = it) }
                ModalityRow("输出", types.output, output = true) { editedTypes = types.copy(output = it) }
                if (types.draw) Row(Modifier.fillMaxWidth().padding(vertical = Spacing.Sm.size),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("生图接口", style = RowTextStyle)
                    Text("OpenAI Images", style = SectionTextStyle)
                }
            }
            if (types.chat && id.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(top = RowPadding))
                if (source.service != null) {
                    SettingsLink("生成参数") { editingGeneration = true }
                    HorizontalDivider()
                }
                SettingsHeading("推理与思考")
                ThinkingSettings(settings) { thinking = it }
            }
        }
    }

    if (editingGeneration && source.service != null) {
        GenerationSettings(generation, source.service.protocol) {
            generation = it
            editingGeneration = false
        }
    }

    fun edited(): ModelDraft {
        val service = requireNotNull(source.service)
        val config = ChatModel(model?.id ?: Uuid.random().toString(), service.id, id,
            if (types.chat || valid) total else EstimatedCapacity,
            if (types.chat || valid) reserved else recommendedOutput(EstimatedCapacity, null),
            settings, maxInput = maxInput, outputLimit = ceiling, estimated = estimated, tokenizer = tokenizer, modalities = types,
            generation = generation)
        return ModelDraft(config, displayName.orEmpty().trim(), edited = true)
    }

    if (editExit != null) {
        SaveOnReturn(editExit, draft, error, edited(), { if (budgetError != null) expanded = true }, invalidField)
    } else {
        PrimaryButton({ save(edited()) }, Modifier.fillMaxWidth().heightIn(min = ItemHeight),
            enabled = source.enabled && error == null) {
            Text(if (!types.chat && saveLabel == "保存并选用") "保存" else saveLabel,
                fontSize = RowTextStyle.fontSize, fontWeight = Title)
        }
    }
}

@Composable
private fun SaveOnReturn(
    exit: ModelEditExit, initial: ModelDraft?, error: String?, draft: ModelDraft,
    revealError: () -> Unit, invalidField: FocusRequester
) {
    val state = exit.state
    val scope = rememberCoroutineScope()
    var invalid by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun save() {
        saving = true
        scope.launch {
            if (state.editModel(draft)) exit.close() else failed = true
            saving = false
        }
    }
    SideEffect {
        exit.back = {
            when {
                saving -> Unit
                draft == initial -> exit.close()
                error != null -> {
                    revealError()
                    invalid = true
                }
                state.library.affectedUses(draft.model).isNotEmpty() -> confirm = true
                else -> save()
            }
        }
    }
    if (invalid) {
        val resume = {
            invalid = false
            invalidField.requestFocus()
            Unit
        }
        PanelDialog(resume, title = { Text("配置未保存") }, text = { Text(error.orEmpty()) },
            dismissButton = { TextButton(exit.close) { Text("放弃修改") } },
            confirmButton = { TextButton(resume) { Text("继续编辑") } })
    }
    if (confirm) ConfirmModelChange(state, draft.model, { confirm = false }, ::save)
    if (failed) PanelDialog({ failed = false }, title = { Text("保存失败") },
        dismissButton = { TextButton({ failed = false }) { Text("继续编辑") } },
        confirmButton = { TextButton({ failed = false; save() }) { Text("重试") } })
}

@Composable
internal fun ConfirmModelChange(state: AppState, model: ChatModel, cancel: () -> Unit, save: () -> Unit) {
    val uses = state.library.affectedUses(model).map { state.library.modelUseLabel(it, state.chats) }
    PanelDialog(cancel, title = { Text("更改模型能力？") },
        text = { Text("以下用途将不再使用此模型\n" + uses.joinToString("\n"),
            Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton(cancel) { Text("取消") } },
        confirmButton = { TextButton({ cancel(); save() }) { Text("确认更改") } })
}

@Composable
private fun ModalityRow(label: String, selected: Set<Modality>, output: Boolean = false, update: (Set<Modality>) -> Unit) {
    FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.Xs.size)) {
        Text(label, Modifier.weight(1f), style = RowTextStyle)
        for (type in Modality.entries) {
            if (!output && type == Modality.Decisions) continue
            val checked = type in selected
            FilterChip(checked, {
                if (!checked && (type == Modality.Decisions || Modality.Decisions in selected)) update(setOf(type))
                else if (!checked) update(selected + type)
                else if (selected.size > 1) update(selected - type)
            }, label = { Text(type.label) }, modifier = Modifier.widthIn(min = TouchTarget),
                contentPadding = PaddingValues(horizontal = Spacing.Xs.size))
        }
    }
}

@Composable
private fun OutputSlider(
    capacity: Int, output: Int, ceiling: Int?, maxInput: Int?, unit: TokenUnit, change: (Int) -> Unit
) {
    val limit = minOf(capacity - 1, ceiling ?: Int.MAX_VALUE)
    val reserved = output.coerceIn(1, limit)
    val input = inputBudget(capacity, reserved, maxInput)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("可用输入", style = SectionTextStyle)
        Text("预留输出", style = SectionTextStyle)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(unit.format(input), style = DetailTitleStyle)
        Text(unit.format(reserved), style = RowTextStyle)
    }
    // 分界点表示输入与输出在总容量中的位置，左移增加输出预留。
    Slider(state = sliderState((capacity - reserved).toFloat(), 0f..capacity.toFloat()),
        onValueChange = { change((capacity - it.roundToInt()).coerceIn(1, limit)) },
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = "分配上下文"
            stateDescription = "可用输入 $input，预留输出 $reserved"
        },
        thumb = { Box(Modifier.size(20.dp).background(Ink, CircleShape)) },
        track = {
            LinearProgressIndicator(progress = { input.toFloat() / capacity }, modifier = Modifier.fillMaxWidth().height(8.dp),
                trackColor = Soft, gapSize = 0.dp, drawStopIndicator = {})
        })
}
