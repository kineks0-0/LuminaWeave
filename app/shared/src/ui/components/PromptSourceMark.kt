package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.theme.Palette
import io.github.kineks0_0.luminaweave.ui.theme.SheetHandle

// 预设传入组件类型名，预览使用已保存的来源名。自定义片段的标题和正文不参与分类。
internal fun promptSourceColor(source: String): Color = when {
    source.startsWith("世界书") -> Palette.SourceWorldBook
    source == "聊天历史" || source.startsWith("消息 ") || source == "待压缩内容" -> Palette.SourceHistory
    source == "角色设定" -> Palette.SourceCharacter
    source == "用户设定" -> Palette.SourcePersona
    source == "示例对话" -> Palette.SourceExample
    source == "本轮输入" -> Palette.SourceInput
    source == "压缩指令" || source.startsWith("记忆摘要") || source.startsWith("阶段摘要") || source.startsWith("阶段概述") -> Palette.SourceCompression
    source.startsWith("文本片段") -> Palette.SourceSnippet
    source == "会话场景" || source.endsWith(" · 场景") -> Palette.SourceScenario
    source == "回复格式" || source.endsWith(" · 回复格式") -> Palette.SourceFormat
    else -> Palette.SourceOther
}

@Composable
internal fun PromptSourceMark(source: String, enabled: Boolean = true, top: Dp = 0.dp, modifier: Modifier = Modifier) {
    val mark = modifier.padding(top = top, end = 10.dp).size(4.dp, 16.dp).clip(CircleShape)
    if (source == "角色与身份") {
        // 示例预览中的合并消息保留一个序号，色块两段对应原来的两个组件。
        Column(mark) {
            for (name in listOf("角色设定", "用户设定")) {
                Spacer(Modifier.fillMaxWidth().weight(1f).background(promptSourceColor(name)))
            }
        }
    } else {
        Spacer(mark.background(if (enabled) promptSourceColor(source) else SheetHandle))
    }
}
