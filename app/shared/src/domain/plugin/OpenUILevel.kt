package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.sdk.PluginStorage

internal enum class OpenUILevel(val label: String, val question: String? = null, val guidance: String? = null) {
    Off("关闭"),
    Auto("按需",
        "下一条回复使用 OpenUI 能明显改善理解、操作或叙事体验吗？明确要求纯文本时选否，明确要求界面时选是。" +
            "否则，只有直接展示或操作有明显价值时才选是，例如对照多条记录、调整数值，或让读者从票据中自行发现矛盾。普通对白和描写用文字已足够时选否。",
        "Focus the card on the specific detail, comparison or action that benefits most from direct presentation. " +
            "One focused card is usually enough. Keep the rest in prose."),
    Prefer("优先",
        "下一条回复中，有没有适合让用户直接看到、读到或操作的内容？明确要求纯文本时选否，明确要求界面时选是。" +
            "只要能自然融入就选是，即使文字也能表达。例如让读者读到角色收到的消息、翻看物件或面对剧情中的抉择。若只能重复正文、硬加道具或打断对话，选否。",
        "Give the card a central part of the reply. In a story, let it deliver a revelation, change how the reader " +
            "understands a line of dialogue or present a real decision. Build the surrounding prose around that moment."),
    Always("每轮", guidance =
        "Include a card even in quiet dialogue. If the scene has no natural object or decision, give one pivotal line " +
            "of dialogue or one perceptible detail its own simple layout. Keep it out of the surrounding prose. " +
            "Never invent a prop, a new event or a choice just to fill the card. Outside fiction, the direct answer itself can be the card.")
}

internal var PluginStorage.openUILevel: OpenUILevel
    get() {
        val saved = get("level")
        return OpenUILevel.entries.find { it.name == saved } ?: when {
            get("generate") == "false" -> OpenUILevel.Off
            get("auto") == "false" -> OpenUILevel.Always
            else -> OpenUILevel.Auto
        }
    }
    set(value) = put("level", value.name)
