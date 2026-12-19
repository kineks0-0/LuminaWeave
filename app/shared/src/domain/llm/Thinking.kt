package io.github.kineks0_0.luminaweave.domain.llm

internal enum class Effort(val value: String, val label: String) {
    None("none", "无"), Auto("auto", "自动"), Minimal("minimal", "极低"),
    Low("low", "低"), Medium("medium", "中"), High("high", "高"),
    XHigh("xhigh", "极高"), Max("max", "Max"), Ultra("ultra", "Ultra");

    companion object {
        fun from(value: String?) = entries.firstOrNull { it.value == value }
    }
}

internal data class EffortSupport(val levels: List<Effort>, val default: Effort? = null) {
    companion object {
        val DeepSeek = EffortSupport(listOf(Effort.None, Effort.Low, Effort.High, Effort.Max), Effort.High)
    }
}

internal data class Thinking(
    val support: EffortSupport? = null,
    val manual: List<Effort> = emptyList(),
    val chat: Effort? = null,
    val compression: Effort? = null,
    val organization: Effort? = null,
    val title: Effort = Effort.None,
    val enabled: Boolean = support != null || manual.isNotEmpty()
) {
    val configuredLevels get() = support?.levels ?: manual
    val levels get() = if (enabled) configuredLevels else emptyList()
    val chatEffort get() = if (!enabled) null else chat ?: Effort.Auto.takeIf { it in levels } ?: support?.default
    // 跟随执行任务的模型，不跨模型复制当前会话的档位。
    val compressionEffort get() = if (!enabled) null else compression ?: chatEffort
    val organizationEffort get() = if (!enabled) null else organization ?: chatEffort

    fun withLevels(detected: EffortSupport?, selected: List<Effort> = manual): Thinking {
        val available = detected?.levels ?: selected
        return copy(
            support = detected, manual = if (detected == null) selected else emptyList(),
            chat = chat?.takeIf { it in available },
            compression = compression?.takeIf { it in available },
            organization = organization?.takeIf { it in available },
            title = title.takeIf { it in available } ?: Effort.None
        )
    }
}
