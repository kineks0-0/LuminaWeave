package io.github.kineks0_0.luminaweave.domain.plugin

import io.github.kineks0_0.luminaweave.sdk.PluginStorage

internal enum class OpenUILevel(val label: String, val question: String? = null, val guidance: String? = null) {
    Off("关闭"),
    Auto("按需", "下一条回复是否适合用 OpenUI 交互界面？可视化或交互能明显提升体验时选是，普通对话或纯文本已足够时选否。"),
    Prefer("优先",
        "下一条回复能否自然融入 OpenUI 卡片？只要有适合展示或交互的内容就选是，包括用信件、线索、物品和选择推进叙事。纯寒暄、明确要求纯文本或没有合适内容时选否。",
        "Prefer an OpenUI card in this reply. In a story, let the card carry part of the scene, such as a letter to read, a clue to inspect or a choice to make. Keep the surrounding prose in character."),
    Always("每轮", guidance = "Include at least one complete openui-lang card in every reply, even in ordinary dialogue. Use it to convey part of the reply itself. Keep surrounding Markdown concise.")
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
