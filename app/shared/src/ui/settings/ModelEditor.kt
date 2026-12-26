package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.ModelDraft
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

@Composable
internal fun ModelEditor(
    draft: ModelDraft?, source: ModelSource, existing: Set<String>, unit: TokenUnit,
    saveLabel: String, save: (ModelDraft) -> Unit
) {
    val model = draft?.model
    val provider = source.service?.icon ?: chatCompletionsIcon
    var choosing by remember { mutableStateOf(false) }
    var modelId by remember {
        val suggested = source.service?.preset?.models?.firstOrNull { it.id !in existing }
        mutableStateOf(model?.modelId ?: suggested?.id.orEmpty())
    }
    var displayName by remember { mutableStateOf(draft?.displayName.orEmpty()) }
    val id = modelId.trim()
    val duplicate = id in existing
    val initial = model?.takeIf { id == it.modelId }
    val info = remember(id, source.options) { source.options.details(id, initial?.modalities) }
    var editedTypes by remember(id) { mutableStateOf(initial?.modalities) }
    val types = if (source.options.imagesOnly || source.options.decisionsOnly) info.modalities else editedTypes ?: info.modalities
    var capacity by remember(id) { mutableStateOf(initial?.capacity?.toString()) }
    var output by remember(id) { mutableStateOf(initial?.takeIf { draft.edited }?.maxOutput?.toString()) }
    var useLatest by remember(id) { mutableStateOf(false) }
    var tokenizer by remember(id) { mutableStateOf(initial?.tokenizer) }
    var thinking by remember(id) { mutableStateOf(initial?.thinking) }
    val settings = thinking ?: info.initialThinking()
    val automatic = info.capacity ?: EstimatedCapacity
    val capacityText = capacity ?: automatic.toString()
    val total = capacityText.toIntOrNull() ?: 0
    val estimated = if (capacity == null) info.capacity == null else initial?.estimated == true && total == initial.capacity
    val maxInput = if (useLatest) info.maxInput ?: initial?.maxInput else initial?.maxInput ?: info.maxInput
    val ceiling = if (useLatest) info.outputLimit ?: initial?.outputLimit else initial?.outputLimit ?: info.outputLimit
    val recommended = recommendedOutput(total, ceiling)
    val outputText = output ?: recommended.toString()
    val reserved = outputText.toIntOrNull() ?: 0
    val withinCapacity = reserved in 1 until total
    val exceedsMax = ceiling != null && reserved > ceiling
    val valid = withinCapacity && !exceedsMax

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
    AppTextField(modelId, { modelId = it }, Modifier.fillMaxWidth(), singleLine = true,
        leadingIcon = { Glyph(modelIcon(id, provider), tint = Color.Unspecified) },
        label = { Text("模型 ID") }, isError = duplicate)
    if (duplicate) Text("该服务已添加此模型", color = MaterialTheme.colorScheme.error)
    AppTextField(displayName, { displayName = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("显示名称（可选）") }, placeholder = { Text("默认使用模型 ID") })

    if (!source.options.imagesOnly && !source.options.decisionsOnly) {
        ModalityRow("输入", types.input) { editedTypes = types.copy(input = it) }
        ModalityRow("输出", types.output, output = true) { editedTypes = types.copy(output = it) }
    }
    if (types.draw && !source.options.imagesOnly) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("生图接口", style = RowTextStyle)
        Text("OpenAI Images", style = SectionTextStyle)
    }
    if (types.chat) {
        if (total > 1) OutputSlider(total, reserved, ceiling, maxInput, unit) { output = it.toString() }
        Row(horizontalArrangement = Arrangement.spacedBy(RowPadding)) {
            AppTextField(capacityText, { capacity = it.filter(Char::isDigit) }, Modifier.weight(1f), singleLine = true,
                label = { Text("上下文容量") }, isError = total < 2,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            AppTextField(outputText, { output = it.filter(Char::isDigit) }, Modifier.weight(1f), singleLine = true,
                label = { Text("最大输出") }, isError = !valid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val message = when {
                exceedsMax -> "最大输出不能超过 ${unit.format(ceiling)}"
                !withinCapacity -> "最大输出须大于 0 且小于上下文容量"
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
        if (id.isNotEmpty()) ThinkingSettings(settings) { thinking = it }
    }
    PrimaryButton({
        val service = source.service ?: return@PrimaryButton
        val config = ChatModel(model?.id ?: Uuid.random().toString(), service.id, id,
            if (valid) total else EstimatedCapacity, if (valid) reserved else recommendedOutput(EstimatedCapacity, null),
            settings, maxInput = maxInput, outputLimit = ceiling, estimated = estimated, tokenizer = tokenizer, modalities = types)
        save(ModelDraft(config, displayName.trim(), edited = true))
    }, Modifier.fillMaxWidth().heightIn(min = ItemHeight), enabled = source.enabled && id.isNotEmpty() && !duplicate && (!types.chat || valid)) {
        Text(if (types.chat) saveLabel else "保存", fontSize = RowTextStyle.fontSize, fontWeight = Title)
    }
}

@Composable
private fun ModalityRow(label: String, selected: Set<Modality>, output: Boolean = false, update: (Set<Modality>) -> Unit) {
    FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Modifier.weight(1f), style = RowTextStyle)
        for (type in Modality.entries) {
            if (!output && type == Modality.Decisions) continue
            val checked = type in selected
            FilterChip(checked, {
                if (!checked && (type == Modality.Decisions || Modality.Decisions in selected)) update(setOf(type))
                else if (!checked) update(selected + type)
                else if (selected.size > 1) update(selected - type)
            }, label = { Text(type.label) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    Slider(value = (capacity - reserved).toFloat(), valueRange = 0f..capacity.toFloat(),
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
