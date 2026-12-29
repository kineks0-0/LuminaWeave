package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsSection
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

@Composable
internal fun GenerationSettings(initial: JsonObject, protocol: ServiceProtocol, done: (JsonObject) -> Unit) {
    var fields by remember { mutableStateOf<Map<String, JsonElement>>(initial) }
    var editing by remember { mutableStateOf<String?>(null) }
    val back = { done(JsonObject(fields)) }
    Dialog(back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DetailPage("生成参数", back, actions = {
            TextButton({ fields = emptyMap() }, enabled = fields.isNotEmpty()) { Text("恢复默认") }
        }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = GroupSpacing)) {
                for (param in SamplingParameter.entries) {
                    if (!param.supported(protocol)) continue
                    val value = (fields[param.key] as? JsonPrimitive)?.doubleOrNull
                    val options = remember(param) {
                        val low = (param.range.start * 20).toInt()
                        val high = (param.range.endInclusive * 20).toInt()
                        (low..high).map { (it / 20.0).toString() }
                    }
                    SettingsLink(param.label, value?.toString() ?: "默认") { editing = param.key }
                    val index = value?.let { ((it - param.range.start) * 20).roundToInt() } ?: -1
                    StepSlider(param.label, options, index, Modifier.padding(bottom = RowPadding)) {
                        fields = fields + (param.key to JsonPrimitive(options[it].toDouble()))
                    }
                }
                HorizontalDivider()
                SettingsSection("自定义参数") {
                    IconButton({ editing = "" }) { Glyph(AppIcons.Plus, "添加参数") }
                }
                for ((key, value) in fields) {
                    if (key !in SamplingParameter.byKey) SettingsLink(key, value.toString()) { editing = key }
                }
            }
        }
        editing?.let { key ->
            ParameterDialog(key, fields, { editing = null }) { name, value ->
                if (key != name || value == null) fields = fields - key
                if (value != null) fields = fields + (name to value)
                editing = null
            }
        }
    }
}

@Composable
private fun ParameterDialog(
    original: String, fields: Map<String, JsonElement>, close: () -> Unit, save: (String, JsonElement?) -> Unit
) {
    val param = SamplingParameter.byKey[original]
    var name by remember { mutableStateOf(original) }
    var text by remember { mutableStateOf(fields[original]?.toString().orEmpty()) }
    val key = name.trim()
    val error = if (param == null) customParameterError(key, fields.keys - original) else null
    val value = remember(text) {
        if (param == null) customParameterValue(text)
        else text.toDoubleOrNull()?.takeIf { it in param.range }?.let { JsonPrimitive(it) }
    }
    PanelDialog(close, title = { Text(param?.label ?: if (original.isEmpty()) "添加参数" else "编辑参数") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.Sm.size)) {
                if (param == null) {
                    AppTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("参数名") }, isError = name.isNotEmpty() && error != null)
                    if (name.isNotEmpty() && error != null) Text(error, color = MaterialTheme.colorScheme.error)
                }
                AppTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = param != null,
                    label = { Text(if (param == null) "值（JSON）" else "数值") },
                    placeholder = { Text(if (param == null) "40、true 或 \"示例\"" else "默认") },
                    keyboardOptions = if (param == null) KeyboardOptions.Default else KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = text.isNotEmpty() && value == null)
                if (param != null) {
                    Text("${param.range.start} ～ ${param.range.endInclusive}", style = NoteTextStyle)
                } else if (text.isNotEmpty() && value == null) {
                    Text("请输入有效的 JSON 值", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        dismissButton = {
            if (original in fields) TextButton({ save(original, null) }) {
                Text(if (param == null) "删除" else "恢复默认")
            }
            TextButton(close) { Text("取消") }
        },
        confirmButton = {
            TextButton({ save(key, value) }, enabled = error == null && value != null) { Text("确定") }
        })
}
