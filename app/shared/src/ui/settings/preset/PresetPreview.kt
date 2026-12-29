package io.github.kineks0_0.luminaweave.ui.settings.preset

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.character.expandNames
import io.github.kineks0_0.luminaweave.domain.chat.ChatMessage
import io.github.kineks0_0.luminaweave.domain.chat.predictionInstructions
import io.github.kineks0_0.luminaweave.domain.chat.predictionParts
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.domain.prompt.*
import io.github.kineks0_0.luminaweave.domain.summary.asCompressionPart
import io.github.kineks0_0.luminaweave.domain.summary.forCompression
import io.github.kineks0_0.luminaweave.domain.worldbook.BookPosition
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldEntry
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.components.DisclosureArrow
import io.github.kineks0_0.luminaweave.ui.components.ModelInput
import io.github.kineks0_0.luminaweave.ui.components.PromptSourceMark
import io.github.kineks0_0.luminaweave.ui.components.SegmentedTabs
import io.github.kineks0_0.luminaweave.ui.components.SegmentTab
import io.github.kineks0_0.luminaweave.ui.theme.*

/** 预设可以尚未关联任何会话。示例只读当前配置，使用主聊天的合成和快照截取规则。 */
internal object PresetExample {
    private const val question = "船票带了吗？"
    private val role = Role("courier", "潮汐", bio = "港城信使，说话简短。", examples = "小雨：雨停了吗？\n潮汐：刚停。")
    private val user = Persona("rain", "小雨", "在渡口等船。")
    private val book = WorldBook("harbor", "港城", listOf(
        WorldEntry("渡口", "旅客从东岸登船。", constant = true, position = BookPosition.BeforeCharacter),
        WorldEntry("信使", "信使随身带着铜制信筒。", constant = true, position = BookPosition.AfterCharacter),
        WorldEntry("船票", "登船时需出示船票。", keys = listOf("船票"))
    ))
    private val local = LocalPrompt("扩展示例", "日落前，末班船即将离港。", "用简短的对话回应。")
    private val dialogue = listOf(
        ChatMessage(1, 0, true, "我们在哪里见？", senderId = user.id),
        ChatMessage(2, 1, false, "七点，钟楼下。")
    )

    fun prediction(settings: PromptSettings, module: PresetModule) = predictionParts(
        settings.order(module).predictionInstructions(), dialogue, role.title, if (module == PresetModule.Reply) "" else "船票"
    )

    fun chat(settings: PromptSettings, history: List<ChatMessage> = dialogue) =
        PromptPlan(role, user, history, question, listOf(book), settings, local, mapOf(user.id to user))
            .compose().parts

    data class Compression(
        val total: Int, val covered: Int, val snapshot: List<PromptPart>, val instructions: List<PromptPart>,
        val modelInput: List<PromptPart>
    )

    fun compression(settings: PromptSettings): Compression {
        val total = minOf(100, settings.historyLimit)
        val covered = if (settings.history) total - minOf(total - 1, settings.retentionTarget()) else 0
        val instructions = settings.compression.instructions { expandNames(it, role.title, user.name) }
        if (covered == 0 || instructions.isEmpty()) return Compression(total, covered, emptyList(), instructions, emptyList())
        val path = List(total) { i ->
            when (i) {
                total - 2 -> ChatMessage(i + 1, i, true, question)
                total - 1 -> ChatMessage(i + 1, i, false, "两张都在。")
                else -> ChatMessage(i + 1, i, i % 2 == 0, "第 ${i + 1} 条原文")
            }
        }
        val snapshot = if (settings.compression.useSnapshot && total > 1) {
            val sent = chat(settings, path.dropLast(2))
            RequestSnapshot(total - 1, 0L, sent).forCompression(path, null, covered) {
                PromptPlan(role, user, path.take(covered), "", listOf(book), settings, local, mapOf(user.id to user))
                    .compose().parts
            }
        } else emptyList()
        val input = snapshot.ifEmpty { path.take(covered).map { it.asCompressionPart() } }
        return Compression(total, covered, snapshot, instructions, input + instructions)
    }
}

@Composable
internal fun PresetPreview(settings: PromptSettings, module: PresetModule, close: () -> Unit) {
    val compressing = module == PresetModule.Compression
    val memory = remember(settings, compressing) { if (compressing) PresetExample.compression(settings) else null }
    val parts = remember(settings, memory, module) {
        if (module.prediction) return@remember PresetExample.prediction(settings, module)
        if (memory == null) PresetExample.chat(settings) else {
            // 示例历史折叠成一行，保留历史组件在主请求中的真实位置。
            val first = memory.snapshot.indexOfFirst { it.dialogue }
            val range = if (memory.covered == 1) "1" else "1–${memory.covered}"
            val raw = PromptPart("user", "第 $range 条原文", "待压缩内容")
            if (first < 0) listOf(raw) else memory.snapshot.flatMapIndexed { index, part ->
                when {
                    !part.dialogue -> listOf(part)
                    index == first -> listOf(raw)
                    else -> emptyList()
                }
            }
        }
    }
    var expanded by remember { mutableStateOf(false) }
    var modelInput by remember(compressing) { mutableStateOf(false) }
    val hasSnapshot = memory != null && memory.snapshot.isNotEmpty()
    DetailPage("${module.label} · 示例预览", close) {
        if (module.prediction && parts.isEmpty()) {
            Text("请启用至少一条预测提示词。", color = Muted)
            return@DetailPage
        }
        if (memory != null && (memory.covered == 0 || memory.instructions.isEmpty())) {
            Text(if (memory.covered == 0) "聊天历史已关闭，当前预设不触发压缩。" else "请启用至少一条压缩提示词。", color = Muted)
            return@DetailPage
        }
        SegmentedTabs(if (modelInput) 1 else 0, 2f) {
            SegmentTab("组件来源", !modelInput) { modelInput = false }
            SegmentTab("模型输入", modelInput) { modelInput = true }
        }
        if (modelInput) {
            ModelInput(memory?.modelInput ?: parts)
            return@DetailPage
        }
        val sources = remember(parts) { parts.fragments() }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = GroupSpacing)) {
            if (memory != null) item {
                Surface(shape = RoundedCornerShape(CompactCardRadius), color = Quiet) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("共 ${memory.total} 条历史，压缩前 ${memory.covered} 条", fontWeight = Title)
                        val kept = if (memory.covered == memory.total) "无" else "第 ${memory.covered + 1}–${memory.total} 条"
                        Text("保留原文 · $kept", color = Muted)
                    }
                }
                if (hasSnapshot) {
                    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("引用主聊天快照", Modifier.weight(1f), fontWeight = Title, fontSize = RowTextStyle.fontSize)
                        Text(if (expanded) "收起" else "展开", color = Muted, fontSize = NoteTextStyle.fontSize)
                        DisclosureArrow(expanded)
                    }
                }
            }
            if (!hasSnapshot || expanded) itemsIndexed(sources, key = { index, _ -> "part-$index" }) { index, fragment ->
                Column(Modifier.animateItem()) { PreviewPart(index, fragment.source, fragment.text.removeSuffix("\n")) }
            }
            if (memory != null) {
                item { HorizontalDivider() }
                item { Text("追加提示词", Modifier.padding(vertical = RowPadding), style = LocalTextStyle.current.merge(SubheadingStyle)) }
                itemsIndexed(memory.instructions) { index, part -> PreviewPart(index, part.source, part.text, "压缩指令") }
            }
        }
    }
}

@Composable
private fun PreviewPart(index: Int, source: String, text: String, mark: String = source) {
    Row(Modifier.padding(vertical = RowPadding)) {
        PromptSourceMark(mark, top = 4.dp)
        Column {
            Text("${index + 1}  $source", fontSize = NoteTextStyle.fontSize, color = Muted)
            Text(text, Modifier.padding(top = 5.dp), style = LocalTextStyle.current.merge(PreviewTextStyle))
        }
    }
    HorizontalDivider()
}
