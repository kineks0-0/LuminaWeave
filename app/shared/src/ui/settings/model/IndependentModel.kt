package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.sdk.PluginStorage
import io.github.kineks0_0.luminaweave.ui.components.CardSheet
import io.github.kineks0_0.luminaweave.ui.components.PanelRow
import io.github.kineks0_0.luminaweave.ui.theme.AppIcons
import io.github.kineks0_0.luminaweave.ui.theme.NoteTextStyle

@Composable
internal fun IndependentModel(
    state: AppState, storage: PluginStorage, preset: String, title: String = "独立模型",
    hint: String = "独立请求可能产生额外费用"
) {
    var picking by remember { mutableStateOf(false) }
    val key = "model:$preset"
    val model = storage.get(key).orEmpty()
    val follow = if (preset == "judge") "跟随全局" else "跟随快速模型"
    val label = if (model.isBlank()) follow else state.library.name(model) ?: "请重新选择"
    PanelRow(AppIcons.Sliders, title, label) { picking = true }
    Text(hint, style = NoteTextStyle)
    if (picking) CardSheet(title, { picking = false }) {
        PanelRow(AppIcons.Document, follow, selected = model.isBlank()) {
            storage.put(key, "")
            picking = false
        }
        ConfiguredModels(state.library, model, accepts = { it.modalities.chat || (preset == "judge" && it.modalities.decisions) }) { _, config ->
            storage.put(key, config.id)
            picking = false
        }
    }
}
