package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.Thinking
import io.github.kineks0_0.luminaweave.ui.components.MenuSetting
import io.github.kineks0_0.luminaweave.ui.components.StepSlider
import io.github.kineks0_0.luminaweave.ui.components.SwitchRow
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val Thinking.chatLabel get() = if (levels.isEmpty()) "" else chatEffort?.label ?: "默认"
private val Thinking.defaultLabel get() = if (support?.default == null && Effort.Auto !in levels) "服务默认" else null

@Composable
internal fun ThinkingSettings(settings: Thinking, change: (Thinking) -> Unit) {
    SwitchRow("推理模型", settings.enabled) { change(settings.copy(enabled = it)) }
    if (!settings.enabled) return
    val levels = settings.levels
    MenuSetting("可用思考强度", if (levels.isEmpty()) "服务默认" else "已选择 ${levels.size} 项") {
        for (level in Effort.entries) {
            Toggle(level.label, level in levels) { checked ->
                val selected = if (checked) (levels + level).sorted() else levels - level
                change(settings.withLevels(null, selected))
            }
        }
    }
    if (levels.isEmpty()) return
    EffortMenu("聊天思考强度", levels, settings.chatEffort, settings.defaultLabel) { change(settings.copy(chat = it)) }
    val follow = "跟随 · ${settings.chatLabel}"
    EffortMenu("记忆压缩", levels, settings.compression, "跟随本模型的聊天强度", follow) { change(settings.copy(compression = it)) }
    EffortMenu("记忆整理", levels, settings.organization, "跟随本模型的聊天强度", follow) { change(settings.copy(organization = it)) }
    val off = if (Effort.None in levels) "无" else "使用首行"
    EffortMenu("标题生成", levels - Effort.None, settings.title.takeUnless { it == Effort.None }, off) {
        change(settings.copy(title = it ?: Effort.None))
    }
}

@Composable
private fun EffortMenu(
    label: String, levels: List<Effort>, value: Effort?, fallback: String?,
    fallbackLabel: String? = fallback, change: (Effort?) -> Unit
) {
    MenuSetting(label, value?.label ?: fallbackLabel.orEmpty()) {
        if (fallback != null) Option(fallback, value == null) { change(null) }
        for (level in levels) Option(level.label, level == value) { change(level) }
    }
}

@Composable
internal fun EffortSlider(settings: Thinking, select: (Effort?) -> Unit) {
    val levels = settings.levels
    if (levels.isEmpty()) return
    if (settings.defaultLabel != null) {
        EffortMenu("思考强度", levels, settings.chatEffort, settings.defaultLabel, change = select)
    } else {
        Row(Modifier.fillMaxWidth().padding(bottom = Spacing.Xs.size), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("思考强度", style = RowTextStyle)
            Text(settings.chatLabel, style = SectionTextStyle)
        }
    }
    StepSlider("思考强度", levels.map { it.label }, levels.indexOf(settings.chatEffort),
        Modifier.padding(bottom = RowPadding)) { select(levels[it]) }
}
