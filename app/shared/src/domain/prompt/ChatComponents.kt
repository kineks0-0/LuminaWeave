package io.github.kineks0_0.luminaweave.domain.prompt

import io.github.kineks0_0.luminaweave.domain.chat.TurnData
import kotlinx.serialization.json.jsonPrimitive
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.tavernMetadata
import io.github.kineks0_0.luminaweave.domain.character.Role

private fun String.withData(data: String?) = if (data == null) this else "$this\n\n$data"

internal fun PromptInput.historyPart(message: io.github.kineks0_0.luminaweave.domain.chat.ChatMessage, body: String): PromptPart {
    val author = message.tavernMetadata?.get("role")?.jsonPrimitive?.content ?: if (message.fromUser) "user" else "assistant"
    return PromptPart(author, body.withData(message.extension(TurnData)), "消息 ${message.id}", speaker(message), purpose = PromptPurpose.History)
}

internal object ChatComponents {
    val character = PromptComponent(Derivation.Reuse) { input ->
        val role = input.role ?: return@PromptComponent
        if (!input.settings.character) return@PromptComponent
        val text = buildString {
            val assistant = Role.Assistant
            if (role.id == assistant.id && role.title == assistant.title && role.bio == assistant.bio) {
                append("你是一个乐于助人的 AI 助手。")
            } else {
                append("请以${role.title}的身份与用户对话。${input.expand(role.bio)}")
            }
            if (role.personality.isNotBlank()) append("\n性格：${input.expand(role.personality)}")
            if (role.scenario.isNotBlank()) append("\n场景：${input.expand(role.scenario)}")
        }
        add(PromptPart("system", text, "角色设定"))
    }

    val identity = PromptComponent(Derivation.Reuse) { input ->
        val user = input.user ?: return@PromptComponent
        add(PromptPart("system", "用户身份：${user.name}。${input.expand(user.bio)}", "用户设定"))
    }

    val examples = PromptComponent(Derivation.Reuse) { input ->
        val text = input.role?.examples ?: return@PromptComponent
        if (input.settings.examples && text.isNotBlank()) {
            add(PromptPart("system", "示例对话：${input.expand(text)}", "示例对话", purpose = PromptPurpose.Example))
        }
    }

    val scene = PromptComponent(Derivation.Reuse) { input ->
        val local = input.local ?: return@PromptComponent
        if (local.scene.isNotBlank()) add(PromptPart("system", local.scene, "${local.name} · 场景"))
    }

    val worldBooks = worldBookComponent()

    val format = PromptComponent(Derivation.Reuse) { input ->
        val local = input.local ?: return@PromptComponent
        val text = listOf(local.format, local.output?.format.orEmpty()).filter { it.isNotBlank() }.joinToString("\n")
        if (text.isNotEmpty()) {
            add(PromptPart("system", text, "${local.name} · 回复格式", purpose = PromptPurpose.Format), "局部输出")
        }
    }

    val recall = PromptComponent(Derivation.Reuse) { input ->
        val output = input.local?.output ?: return@PromptComponent
        val guidance = "按角色实际见闻回应，区分亲历和听说。让回忆自然影响称呼、态度和选择，无需复述。以最新明确现状为准。\n"
        if (output.recall.isNotBlank()) add(PromptPart("system", guidance + output.recall, "长期记忆", purpose = PromptPurpose.Recall))
        if (output.excerpts.isNotEmpty()) {
            val prefix = if (output.recall.isBlank()) guidance else ""
            val past = output.excerpts.joinToString("\n", prefix = prefix + "过去的经历（仅供回忆）\n")
            add(PromptPart("system", past, RelatedEvents, purpose = PromptPurpose.Recall))
        }
    }

    val history = PromptComponent { input ->
        input.summary?.forEach { add(it, it.source) }
        for ((index, message) in input.history.withIndex()) {
            val body = input.promptHistory[index]
            val source = "消息 ${message.id}"
            if (body.isBlank()) skip(source, "正则移除", message.text)
            else add(input.historyPart(message, body),
                if (body == message.text) "聊天历史" else "聊天历史 · 正则替换", message.text)
        }
    }

    val turn = PromptComponent { input ->
        if (input.turn.isBlank()) return@PromptComponent
        val source = input.sent?.let { "消息 ${it.id}" } ?: "本轮输入"
        val speaker = input.sent?.let(input::speaker) ?: input.persona?.name.orEmpty()
        val body = input.promptTurn
        if (body.isBlank()) skip(source, "正则移除", input.turn)
        else add(PromptPart("user", body.withData(input.sent?.extension(TurnData) ?: input.turnData), source, speaker, purpose = PromptPurpose.Turn),
            if (body == input.turn) "本轮输入" else "本轮输入 · 正则替换", input.turn)
    }
}
