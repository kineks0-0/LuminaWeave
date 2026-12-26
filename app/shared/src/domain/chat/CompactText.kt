package io.github.kineks0_0.luminaweave.domain.chat

import io.github.kineks0_0.luminaweave.domain.plugin.CardCaptions
import kotlinx.serialization.json.*
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

internal fun ASTNode.matchesFence(content: CharSequence, language: String): Boolean {
    if (type != MarkdownElementTypes.CODE_FENCE) return false
    val tag = children.getOrNull(1)?.takeIf { it.type == MarkdownTokenTypes.FENCE_LANG } ?: return false
    return content.substring(tag.startOffset, tag.endOffset).trim() == language
}

private fun fences(text: String, languages: Set<String>): List<Pair<String, IntRange>> = buildList {
    if (languages.none { it in text }) return@buildList
    val parser = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable)
    fun visit(node: ASTNode) {
        if (node.type == MarkdownElementTypes.CODE_FENCE) {
            val tag = languages.firstOrNull { node.matchesFence(text, it) } ?: return
            add(tag to (node.startOffset until node.endOffset))
        } else node.children.forEach { visit(it) }
    }
    visit(parser.buildMarkdownTreeFromString(text as CharSequence))
}

private const val Literal = """"(?:\\.|[^"\\])*""""
private val staticLabel = Regex("""\b(Text|Label|Badge|Button)\(\s*($Literal)(?:\s*,\s*(?:$Literal|@ToAssistant\($Literal\)))*\s*\)""")
private val staticLayout = Regex("""root\s*=\s*(?:#|(?:Col|Row|Card)\(\s*\[\s*#(?:\s*,\s*#)*\s*]\s*\))""")

/** 没有随回复生成说明的旧卡，仅展开完全由静态文字和按钮组成的布局。 */
private fun staticCard(raw: String): String? {
    val lines = raw.trim().lines()
    if (lines.size < 3 || lines.last().trim() !in setOf("~~~", "```")) return null
    val labels = mutableListOf<String>()
    val shape = staticLabel.replace(lines.drop(1).dropLast(1).joinToString("\n").trim()) {
        val text = runCatching { Json.parseToJsonElement(it.groupValues[2]).jsonPrimitive.content }.getOrNull()
            ?: return@replace it.value
        labels.add(if (it.groupValues[1] == "Button") "可选 · $text" else text)
        "#"
    }
    return labels.joinToString("\n").takeIf { it.isNotBlank() && staticLayout.matches(shape) }
}

/** 只替换仍在原位置可辨认的完整卡片。删除其中一张后，不把它的说明挪给下一张。 */
internal fun compactText(
    message: ChatMessage?, text: String, blocks: Map<String, String> = emptyMap(), placeholder: Boolean = false
): String {
    if (text.isBlank() || ("openui-lang" !in text && blocks.isEmpty())) return text
    val card = "openui-lang"
    val visible = fences(text, blocks.keys + card)
    if (visible.isEmpty()) return text
    val captions = message?.extension("plugin:${CardCaptions.id}")?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject["cards"]?.jsonArray }.getOrNull()
    }
    val originals = if (captions == null) emptyList() else fences(message.text, setOf(card)).map { message.text.substring(it.second) }
    val matched = captions?.size == originals.size && originals.size == visible.count { it.first == card }
    return buildString {
        var start = 0
        var index = 0
        for ((tag, range) in visible) {
            append(text, start, range.first)
            val raw = text.substring(range)
            if (tag != card) append(blocks.getValue(tag))
            else {
                val caption = if (matched && originals[index] == raw) (captions[index] as? JsonPrimitive)?.contentOrNull else null
                val replacement = when {
                    caption != null -> caption
                    placeholder -> "[OpenUI]"
                    message != null && !message.fromUser && "plugin:${CardCaptions.id}" !in message.extensions -> staticCard(raw) ?: raw
                    else -> raw
                }
                append(replacement)
                index++
            }
            start = range.last + 1
        }
        append(text, start, text.length)
    }
}
