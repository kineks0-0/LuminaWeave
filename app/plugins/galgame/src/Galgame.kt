package io.github.kineks0_0.luminaweave.plugins

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.sdk.*
import kotlinx.serialization.json.*

object Galgame : ChatPlugin, OutputPlugin {
    override val id = "luminaweave.visual-novel"
    override val name = "剧情阅读"
    override val chatTitle = "视觉小说"
    override val replyTitle = "对白卡片"
    override val optional = setOf("luminaweave.mvu")
    override val scene = "以当前角色的视角接续眼前的场景，结合上一轮动作和对白，不替用户决定行动。"

    override fun fields() = listOf(OutputField(
        instruction = "结合本轮剧情，为用户提供方向不同的行动选项，每个选项不超过十二字。",
        example = buildJsonObject { putJsonArray("choices") { add("进去查看"); add("留在门口等候") } },
        structure = """输出一个 JSON 对象 {"choices":["选项1","选项2"]}。每轮都必须输出 choices 数组，至少包含两个不同的选项，数量无上限。"""
    ))

    fun choices(data: JsonObject): List<String> = (data["choices"] as? JsonArray)?.mapNotNull {
        (it as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
    }?.distinct()?.takeIf { it.size >= 2 } ?: emptyList()

    override fun receive(field: OutputField, data: JsonObject) = data.takeIf { choices(it).isNotEmpty() }

    @Composable
    private fun Choices(line: Dialogue, choose: (String) -> Unit) {
        val options = remember(line.extension) {
            line.extension?.let { runCatching { choices(Json.parseToJsonElement(it).jsonObject) }.getOrNull() }.orEmpty()
        }
        if (options.isEmpty()) return
        FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), maxItemsInEachRow = 2,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            options.forEach { option ->
                FilledTonalButton({ choose(option) }, Modifier.weight(1f)) { Text(option) }
            }
        }
    }

    @Composable
    override fun Reply(line: Dialogue, portrait: @Composable (Modifier) -> Unit, choose: (String) -> Unit) {
        Card {
            portrait(Modifier.fillMaxWidth().height(164.dp))
            Column(Modifier.padding(16.dp)) {
                Text(line.text, style = MaterialTheme.typography.bodyLarge)
                Choices(line, choose)
            }
        }
    }

    @Composable
    override fun Chat(
        session: PluginSession, count: Int, line: (Int) -> Dialogue, busy: Boolean, portrait: @Composable (Modifier) -> Unit,
        panel: @Composable (Int) -> Unit, choose: (Int, String) -> Unit, branches: () -> Unit,
        original: (Int) -> Unit, send: () -> Unit
    ) {
        var index by remember(session.branchId, count) { mutableIntStateOf(count - 1) }
        val page = line(index)
        var hidden by remember { mutableStateOf(false) }
        val ink = Color(0xff161b28)
        Box(Modifier.fillMaxSize().background(ink)) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(if (hidden) 1f else .6f)) {
                Box {
                    portrait(Modifier.fillMaxWidth())
                    if (!hidden) Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        .42f to ink.copy(alpha = 0f), .8f to ink.copy(alpha = .85f), 1f to ink
                    )))
                }
            }
            Surface(color = ink.copy(alpha = .68f), contentColor = Color.White, shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) {
                Row {
                    TextButton(branches) { Text("分支", color = Color.White) }
                    TextButton({ original(index) }) { Text("原文", color = Color.White) }
                    TextButton({ hidden = !hidden }) { Text(if (hidden) "显示对白" else "隐藏对白", color = Color.White) }
                }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.52f),
                verticalArrangement = Arrangement.Bottom) {
                val scroll = key(page.id) { rememberScrollState() }
                Column(Modifier.weight(1f, fill = false).verticalScroll(scroll)) {
                    panel(index)
                    if (!hidden) Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                        LaunchedEffect(page.streaming, page.text) { if (page.streaming) scroll.scrollTo(scroll.maxValue) }
                        Text(page.text, color = Color.White, style = MaterialTheme.typography.titleMedium)
                        if (!busy) Choices(page) { choose(index, it) }
                    }
                }
                if (!hidden) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ index-- }, enabled = index > 0) { Text("上一幕", color = Color.White.copy(if (index > 0) 1f else .4f)) }
                        Text("${index + 1} / $count", color = Color.White)
                        if (index < count - 1) TextButton({ index++ }) { Text("下一幕", color = Color.White) }
                        else TextButton(send, enabled = !busy) { Text(if (busy) "生成中" else "继续", color = Color.White) }
                    }
                }
            }
        }
    }
}
