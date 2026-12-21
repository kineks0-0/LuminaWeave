package io.github.kineks0_0.luminaweave.ui.art

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.*
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.ui.settings.ConfiguredModels
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtSheet(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    PanelSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageInset)
            .padding(bottom = 24.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = PanelTitleStyle)
                TextButton(close) { Text("关闭") }
            }
            content()
        }
    }
}

@Composable
internal fun ImageServiceLink(state: AppState, withImages: Boolean? = null) {
    val library = state.library
    val current = library.imageModel
    var show by remember { mutableStateOf(false) }
    SettingsLink("生图模型", library.modelLabel(current?.id) ?: "尚未配置") { show = true }
    if (withImages == true && current != null && !current.modalities.edit) {
        Text("当前模型不支持图片输入，请更换模型或移除图片", color = MaterialTheme.colorScheme.error)
    } else if (withImages == false && current != null && !current.modalities.draw) {
        Text("当前模型仅支持编辑，请添加图片或更换模型", color = MaterialTheme.colorScheme.error)
    }
    if (!show) return
    ArtSheet(if (withImages == true) "选择图生图模型" else "选择生图模型", { show = false }) {
        val eligible: (ChatModel) -> Boolean = { it.modalities.supportsImage(withImages) }
        ConfiguredModels(library, current?.id, accepts = eligible) { _, model ->
            state.selectImageModel(model.id)
            show = false
        }
        if (library.configs.values.none(eligible)) {
            Text(when (withImages) {
                true -> "需要支持图片编辑的模型"
                false -> "需要支持文生图的模型"
                null -> "需要支持图片输出的模型"
            }, style = NoteTextStyle)
        }
        SettingsLink("模型服务") {
            show = false
            state.openServices(current?.serviceId ?: library.services.keys.firstOrNull())
        }
    }
}
