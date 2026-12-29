package io.github.kineks0_0.luminaweave.ui.settings.plugin

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.plugins.tavern.TavernSession
import io.github.kineks0_0.luminaweave.domain.chat.StoppedReply
import io.github.kineks0_0.luminaweave.domain.llm.MvuFormat
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.RequestStrategy
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.matchesMvuTarget
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.mvuOptions
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.supportsMvuAnalysis
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.NumberSetting
import io.github.kineks0_0.luminaweave.ui.settings.model.IndependentModel
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun MvuSheet(state: AppState, close: () -> Unit) {
    val chat = state.current
    val preset = chat.preset.id
    val storage = state.mvu.storage
    fun save(key: String, value: Any) = storage.put("$key:$preset", value.toString())
    SheetDetail("MVU 变量更新", close) {
        if (!chat.supportsMvuAnalysis()) {
            Text("当前角色卡未配置分步解析，变量随回复更新。", style = RowTextStyle)
            return@SheetDetail
        }
        SwitchRow("额外模型解析", chat.separateMvu) { save("separate", it) }
        if (!chat.separateMvu) return@SheetDetail
        val options = storage.mvuOptions(preset)
        IndependentModel(state, storage, preset)
        SwitchRow("回复后自动解析", options.auto) { save("auto", it) }
        if (options.auto) {
            NumberSetting("最少回复字数", options.minimum, 0, "字") { save("minimum", it) }
            RuleField("触发标签", options.trigger) { save("trigger", it) }
        }
        var picking by remember { mutableStateOf("") }
        PanelRow(AppIcons.Sliders, "应答格式", options.format.label) { picking = "format" }
        PanelRow(AppIcons.Sliders, "请求策略", options.strategy.label) { picking = "strategy" }
        if (picking == "format") CardSheet("应答格式", { picking = "" }) {
            for (format in MvuFormat.entries) PanelRow(AppIcons.Document, format.label, selected = options.format == format) {
                save("format", format.name)
                picking = ""
            }
        }
        if (picking == "strategy") CardSheet("请求策略", { picking = "" }) {
            for (strategy in RequestStrategy.entries) PanelRow(AppIcons.Document, strategy.label, selected = options.strategy == strategy) {
                save("strategy", strategy.name)
                picking = ""
            }
        }
        NumberSetting("最多请求次数（1–8）", options.attempts, 1, "次") { save("attempts", it.coerceAtMost(8)) }
        NumberSetting("携带历史消息", options.history, 0) { save("history", it) }
        RuleField("包含世界书条目", options.include) { save("include", it) }
        RuleField("排除世界书条目", options.exclude) { save("exclude", it) }
        AppTextField(options.instructions, { save("instructions", it) }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
            label = { Text("附加解析指令") }, minLines = 2)
        MvuActions(state.tavern.session ?: return@SheetDetail)
    }
}

@Composable
private fun RuleField(label: String, value: String, change: (String) -> Unit) {
    AppTextField(value, change, Modifier.fillMaxWidth().padding(vertical = 6.dp),
        label = { Text("$label（正则）") }, singleLine = true)
}

@Composable
internal fun MvuActions(session: TavernSession) {
    val chat = session.chat
    val branch = session.branch
    if (!chat.separateMvu || chat.inHistory) return
    val message = branch.messages.lastOrNull() ?: return
    if (message.fromUser || message.interrupted || message.parentId == 0 || message.extension(StoppedReply) != null) return
    val engine = session.state.mvu
    val pending = branch.analysis
    if (pending != null) {
        TextButton({ pending.cancel() }) { Text("停止解析") }
        return
    }
    var editing by remember(message) { mutableStateOf(false) }
    val preview = branch.analysisPreview?.takeIf { branch.matchesMvuTarget(it.target) && chat.preset.id == it.preset }
    val parsed = chat.storyReplay?.update(message) != null
    Row {
        TextButton({ engine.start(chat) }, enabled = !chat.busy) { Text(if (parsed) "重新解析" else "解析本轮") }
        TextButton({ editing = true }, enabled = !chat.busy) { Text(if (preview == null) "增量校正" else "查看校正") }
        if (engine.canUndo(branch)) TextButton({ engine.undo(chat) }, enabled = !chat.busy) { Text("撤销") }
    }
    branch.analysisError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = NoteTextStyle) }
    val correction: @Composable ColumnScope.() -> Unit = {
        if (preview == null) {
            var direction by remember { mutableStateOf("") }
            AppTextField(direction, { direction = it }, Modifier.fillMaxWidth(), minLines = 2,
                label = { Text("校正要求") })
            TextButton({
                engine.start(chat, correction = direction)
                editing = false
            }, enabled = direction.isNotBlank()) { Text("生成预览") }
        } else {
            val changes = variableRows(preview.after, preview.before, true)
            if (changes.isEmpty()) Text("没有变化")
            for ((path, value) in changes) Text("$path   $value", Modifier.padding(vertical = 6.dp))
            Row {
                TextButton({ branch.analysisPreview = null; editing = false }) { Text("放弃") }
                TextButton({ engine.confirm(chat); editing = false }, enabled = changes.isNotEmpty()) { Text("应用校正") }
            }
        }
    }
    if (editing) {
        if (preview == null) SheetDetail("增量校正", { editing = false }, correction)
        else CardSheet("增量校正", { editing = false }, content = correction)
    }
}
