package io.github.kineks0_0.luminaweave.ui.chat.panels

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.library.bookUses
import io.github.kineks0_0.luminaweave.ui.components.NavSwitch
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import io.github.kineks0_0.luminaweave.ui.components.modelIcon
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun ChatOptionsPanel(state: AppState, go: (Panel?) -> Unit) {
    PanelTitle("会话选项")
    PanelRow(state.library.modelIcon(state.library.models[state.current.id]), "聊天模型", state.modelName) { go(Panel.Model) }
    PanelRow(AppIcons.User, "我的身份",
        state.library.name(state.library.persona(state.current)).orEmpty()) { go(Panel.Persona) }
    val bookCount = if (state.library.settingsFor(state.current.preset).usesBooks) {
        "${state.library.bookUses(state.current).count { !it.disabled }} 本"
    } else "预设已关闭"
    PanelRow(AppIcons.Book, "世界书", bookCount) { go(Panel.Books) }
    PanelRow(AppIcons.Document, "正则", "${state.current.scripts.size} 条") { go(Panel.Regex) }
    PanelRow(AppIcons.Sliders, "提示词预设", state.current.preset.title) { go(Panel.Preset) }
    val coverage = state.current.summary?.let { "第 1–${it.covered} 条" } ?: "暂无摘要"
    PanelRow(AppIcons.Document, "记忆与摘要", coverage) { go(Panel.Memory) }
    val plugins = state.plugins.chatPlugins
    val scripts = if (state.current.tavernEnabled) state.current.role.tavernScripts else emptyList()
    if (plugins.isNotEmpty() || scripts.isNotEmpty()) {
        val count = plugins.count { state.plugins.active(it, state.current) } +
            scripts.count { state.plugins.scriptEnabled(state.current, it) }
        PanelRow(AppIcons.List, "会话插件", "已开启 $count 个") { go(Panel.Plugins) }
    }
    if (state.current.openings.size > 1) {
        val opening = state.current.active.opening
        PanelRow(AppIcons.Chat, "切换开场白", state.current.openingLabel(opening)) { go(Panel.Opening) }
    }
    if (state.current.branches.size > 1) {
        PanelRow(AppIcons.Branch, "分支总览") { go(Panel.Overview) }
    }
    PanelRow(AppIcons.User, "角色详情", state.current.role.title) {
        state.show(state.current.role)
    }
    HorizontalDivider(Modifier.padding(vertical = RowPadding))
    NavSwitch(state)
    if (!state.showNav) {
        HorizontalDivider(Modifier.padding(vertical = RowPadding))
        PanelRow(AppIcons.List, "会话列表") { state.tab = Tab.Sessions; go(null) }
        PanelRow(AppIcons.Book, "资料库") { state.tab = Tab.Library; go(null) }
        PanelRow(AppIcons.Settings, "设置") { state.tab = Tab.Settings; go(null) }
    }
}
