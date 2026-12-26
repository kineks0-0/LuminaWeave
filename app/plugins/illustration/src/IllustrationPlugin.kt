package io.github.kineks0_0.luminaweave.plugins

import io.github.kineks0_0.luminaweave.sdk.NativePlugin

object IllustrationPlugin : NativePlugin {
    override val id = "luminaweave.illustration"
    override val name = "对话插图"

    interface Rule {
        val enabled: Boolean
        val tag: Boolean
        val interval: Int
        val judge: Boolean
        val all: Boolean
    }

    data class Plan(val index: Int, val judge: Boolean)

    fun plans(groups: List<Rule>, floor: Int, tagged: Boolean) = groups.mapIndexedNotNull { index, group ->
        if (!group.enabled) return@mapIndexedNotNull null
        val checks = buildList {
            if (group.tag) add(tagged)
            if (group.interval > 0) add(floor % group.interval == 0)
        }
        // 确定条件已能决定结果时，跳过模型判断。
        when {
            group.all && false in checks -> null
            !group.all && true in checks -> Plan(index, false)
            group.judge -> Plan(index, true)
            group.all && checks.isNotEmpty() -> Plan(index, false)
            else -> null
        }
    }
}
