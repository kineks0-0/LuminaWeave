package io.github.kineks0_0.luminaweave.domain.worldbook

internal enum class EntryIssue(val label: String, val page: Int) {
    Title("请填写条目名称", 0), Body("请填写条目正文", 0),
    AI("请填写 AI 触发条件", 1), Keys("请填写主关键词", 1), Pattern("请修正主关键词正则", 1),
    Secondary("请修正附加关键词正则", 1), Scan("请检查扫描深度", 1),
    Probability("请填写 0 至 100 的触发概率", 1), Delay("请填写延迟轮数", 1),
    Sticky("请填写持续轮数", 1), Cooldown("请填写冷却轮数", 1), Weight("请填写组内权重", 1),
    Depth("请填写插入深度", 2), Outlet("请填写插槽名称", 2), Order("请检查插入顺序", 2)
}

internal fun List<String>.withPending(text: String) =
    if (text.isBlank() || text.trim() in this) this else this + text.trim()

internal data class EntryDraft(
    val entry: WorldEntry = WorldEntry(),
    val keyword: String = "",
    val secondary: String = "",
    val depth: String = entry.scanDepth?.toString().orEmpty(),
    val order: String = entry.insertionOrder?.toString()?.removeSuffix(".0").orEmpty(),
    val invalidNumbers: Map<EntryIssue, String> = emptyMap()
) {
    val value = entry.copy(
        title = entry.title.trim(), keys = entry.keys.withPending(keyword),
        secondaryKeys = entry.secondaryKeys.withPending(secondary),
        scanDepth = depth.toIntOrNull(), insertionOrder = order.toDoubleOrNull()?.takeIf { it.isFinite() }
    )

    val issue: EntryIssue? get() = with(value) {
        when {
            title.isEmpty() -> EntryIssue.Title
            text.isBlank() -> EntryIssue.Body
            enabled && unsupported == null && !constant && rules.aiCondition?.isBlank() == true -> EntryIssue.AI
            enabled && unsupported == null && !constant && rules.aiCondition == null && keys.isEmpty() -> EntryIssue.Keys
            enabled && unsupported == null && invalidKey != null ->
                if (invalidKey in keys) EntryIssue.Pattern else EntryIssue.Secondary
            !constant && depth.isNotEmpty() && scanDepth == null -> EntryIssue.Scan
            position == BookPosition.Outlet && rules.outlet.isBlank() -> EntryIssue.Outlet
            order.isNotBlank() && insertionOrder == null -> EntryIssue.Order
            else -> invalidNumbers.keys.firstOrNull {
                when (it) {
                    EntryIssue.Weight -> rules.group.isNotBlank()
                    EntryIssue.Depth -> position == BookPosition.AtDepth
                    else -> true
                }
            }
        }
    }
}
