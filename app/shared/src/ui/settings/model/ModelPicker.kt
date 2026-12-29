package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.ui.settings.components.GroupDivider
import io.github.kineks0_0.luminaweave.ui.theme.AppIcons
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.SectionTextStyle

@Composable
internal fun ModelPicker(state: AppState, go: (Panel?) -> Unit, back: (() -> Unit)?) {
    val settings = state.tab == Tab.Settings
    val selected = state.library.models[if (settings) 0 else state.current.id]
    PanelTitle(if (settings) "聊天模型" else "选择聊天模型", back)
    val current = state.library.configs[selected]
    if (current != null) EffortSlider(current.thinking) { state.setChatEffort(current.id, it) }
    ConfiguredModels(state.library, selected, chatPicker = true) { service, model ->
        if (service.needsKey) state.editService(service, model) else {
            state.configureModel(state.library.items.first { it.id == model.id })
            if (model.thinking.levels.isEmpty()) go(null)
        }
    }
    if (state.library.services.isNotEmpty()) GroupDivider()
    for (service in state.library.services.values) {
        if (service.protocol in ServiceProtocol.chatProtocols && !state.library.hasModels(service.id)) {
            PanelRow(service.icon, "为「${service.name}」添加模型") { state.editService(service) }
        }
    }
    for (preset in ServicePreset.entries) {
        if (state.library.services.values.none { it.preset == preset }) {
            PanelRow(serviceIcon(preset.label, preset.baseUrl), "添加 ${preset.label} 服务") {
                state.editService(preset.newService())
            }
        }
    }
    PanelRow(chatCompletionsIcon, "自定义服务", "OpenAI 兼容") { state.editService() }
    if (state.developerMode || demoModel in state.library.items) {
        PanelRow(AppIcons.HardDrive, "模拟模型", "本地", selected == demoModel.id, showChevron = false) {
            state.configureModel()
            go(null)
        }
    }
}

@Composable
internal fun ConfiguredModels(
    library: LibraryData, selected: String?, chatPicker: Boolean = false,
    accepts: (ChatModel) -> Boolean = { it.modalities.chat }, choose: (ChatService, ChatModel) -> Unit
) {
    for (service in library.services.values) {
        val models = library.configs.values.filter { it.serviceId == service.id && accepts(it) }
        if (models.isEmpty()) continue
        Text(service.name, style = SectionTextStyle)
        val icon = service.icon
        for (model in models) {
            val title = library.name(model.id) ?: model.modelId
            PanelRow(modelIcon(model.modelId, icon), title, if (chatPicker) model.thinking.chatLabel else "",
                selected = model.id == selected, showChevron = !chatPicker) {
                choose(service, model)
            }
        }
    }
}
