package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.ModelBatch
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.library.demoModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.DecisionProvider
import io.github.kineks0_0.luminaweave.domain.llm.Modalities
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.ServiceBalance
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.settings.components.GroupDivider
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch

internal class ModelGroup(val service: ChatService?, val models: List<LibraryItem>) {
    val id get() = service?.id ?: demoModel.id
    val name get() = service?.name ?: "本地"
    val icon get() = service?.icon ?: AppIcons.HardDrive
}

// 首页计数和管理页使用同一份分组。匹配服务名时展示全组，否则只展示匹配的模型。
internal fun LibraryData.modelGroups(query: String = "", output: Modality? = null): List<ModelGroup> {
    val term = query.trim()
    val grouped = items.filter {
        it.kind == Kind.Model && (output == null || output in (configs[it.id]?.modalities ?: Modalities()).output)
    }.groupBy { configs[it.id]?.serviceId }
    val ids = if (output == null) grouped.keys + services.keys else grouped.keys
    return ids.mapNotNull { id ->
        val items = grouped[id].orEmpty()
        val group = ModelGroup(services[id], items)
        if (group.name.contains(term, ignoreCase = true)) group else {
            val matches = items.filter {
                displayName(it).contains(term, ignoreCase = true) ||
                    configs[it.id]?.modelId.orEmpty().contains(term, ignoreCase = true)
            }
            if (matches.isEmpty()) null else ModelGroup(group.service, matches)
        }
    }
}

private class Editor(val mode: ServiceMode, val service: ChatService?, val item: LibraryItem? = null)

internal class ModelEditExit(val state: AppState, val close: () -> Unit) {
    var back = close
}

@Composable
internal fun ModelServicesPage(state: AppState) {
    var query by remember { mutableStateOf("") }
    var output by remember { mutableStateOf<Modality?>(null) }
    val scroll = rememberScrollState()
    val sources = rememberModelSources(state)
    var choosing by remember { mutableStateOf(state.initialServiceId == null) }
    var editor by remember { mutableStateOf<Editor?>(null) }
    var batchService by remember { mutableStateOf<ChatService?>(null) }
    fun addModels(service: ChatService) {
        if (service.needsKey) editor = Editor(ServiceMode.Connection, service)
        else batchService = service
    }
    if (state.initialServiceId != null) {
        DetailPage("模型服务", { state.panel = null }, {
            IconButton({ choosing = true }) { Glyph(AppIcons.Plus, "添加模型服务") }
        }) {
            for (service in state.library.services.values) key(service) {
                LaunchedEffect(service) { state.refreshBalance(service) }
            }
            val hint = if (LocalCompactLayout.current && LocalDensity.current.fontScale > 1f) "服务或模型" else "搜索服务或模型"
            SearchRow(hint, query, { query = it }) {
                ModelOutputFilter(output) { output = it }
            }
            val groups = state.library.modelGroups(query, output).sortedByDescending { it.id == state.initialServiceId }
            Column(Modifier.verticalScroll(scroll)) {
                if (groups.isEmpty()) Text(if (query.isBlank() && output == null) "尚未配置模型服务" else "没有找到服务或模型",
                    style = SectionTextStyle)
                groups.forEachIndexed { index, group ->
                    if (index > 0) GroupDivider()
                    key(group.id) { ServiceGroup(state, group, ::addModels) { editor = it } }
                }
            }
        }
    }
    DetailOverlay(Unit.takeIf { choosing }) {
        ProviderPicker(back = {
            if (state.initialServiceId == null) state.panel = null
            else choosing = false
        }) { editor = Editor(ServiceMode.NewService, it) }
    }
    DetailOverlay(editor) { current ->
        val item = current.item
        val model = state.library.configs[item?.id]
        if (item != null && model == null) {
            // 删除确认框提交成功后返回原列表。
            LaunchedEffect(item) { editor = null }
            return@DetailOverlay
        }
        val title = when (current.mode) {
            ServiceMode.Connection -> "编辑连接"
            ServiceMode.NewService -> current.service?.name ?: "自定义服务"
            else -> "编辑模型"
        }
        val exit = remember(current) { ModelEditExit(state) { editor = null } }
        val autoSave = model != null && current.service?.needsKey == false
        DetailPage(title, { exit.back() }, {
            if (current.mode == ServiceMode.Model && current.service != null && !current.service.needsKey) {
                IconButton({ addModels(current.service) }) { Glyph(AppIcons.ListChecks, "批量添加模型") }
            }
        }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = RowPadding)) {
                ServiceForm(state, current.service, model, current.mode, sources, editExit = exit.takeIf { autoSave }) {
                    if (choosing) {
                        query = ""
                        output = null
                        choosing = false
                        if (state.initialServiceId == null) state.panel = null
                    }
                    editor = null
                }
                if (item != null) TextButton({ state.deleting = item },
                    Modifier.fillMaxWidth().padding(top = RowPadding).heightIn(min = TouchTarget),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text("删除模型")
                }
                val service = current.service
                if (current.mode == ServiceMode.Connection && service != null && !state.library.hasModels(service.id)) {
                    DeleteService(state, service) { editor = null }
                }
            }
        }
    }
    batchService?.let { service ->
        LaunchedEffect(state) { state.loadCatalog() }
        val catalog = state.catalog ?: return@let
        val source = sources.get(service, catalog)
        val existing = state.library.configs.values.filter { it.serviceId == service.id }.mapTo(mutableSetOf()) { it.modelId }
        ChooseModels(source, existing, emptyList(), false, state.library.tokenUnit,
            { batchService = null }, source.pending, direct = true) { ids ->
            val batch = ModelBatch(service.id)
            batch.applySelection(ids, existing, source.options)
            batch.save(state, service)
            source.pending.value = emptySet()
            batchService = null
        }
    }
}

@Composable
private fun DeleteService(state: AppState, service: ChatService, done: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    TextButton({ confirm = true }, Modifier.fillMaxWidth().heightIn(min = TouchTarget), colors = colors) {
        Text("删除服务")
    }
    if (!confirm) return
    val scope = rememberCoroutineScope()
    val cancel = { if (!state.saving) confirm = false }
    PanelDialog(
        onDismissRequest = cancel,
        title = { Text("删除「${service.name}」？", fontWeight = Title) },
        text = { Text(if (state.storageFailed) "保存失败，服务未删除" else "将删除此服务的连接配置和 API 密钥。") },
        dismissButton = { TextButton(cancel, enabled = !state.saving) { Text("取消") } },
        confirmButton = {
            TextButton({
                scope.launch {
                    if (state.deleteService(service.id)) {
                        confirm = false
                        done()
                    }
                }
            }, enabled = !state.saving && !state.storageFailed, colors = colors) { Text("删除") }
        }
    )
}

internal val ServiceBalance.label: String
    get() {
        val value = result
        if (loading || value == null) return "查询中…"
        return listOfNotNull(
            value.key?.let { if (it == "不限额") "Key 不限额" else "Key 剩余 $it" },
            value.account?.let { "账户余额 $it" }, value.error
        ).joinToString(" · ")
    }

@Composable
internal fun RefreshBalanceButton(state: AppState, service: ChatService) {
    val balance = service.balance ?: return
    IconButton({ state.refreshBalance(service, force = true) },
        Modifier.size(TouchTarget), enabled = !balance.loading) {
        Glyph(AppIcons.Retry, "刷新${service.name}余额", size = IconSizes.Medium, tint = Muted)
    }
}

@Composable
private fun ServiceGroup(state: AppState, group: ModelGroup, add: (ChatService) -> Unit, edit: (Editor) -> Unit) {
    val service = group.service
    Row(Modifier.fillMaxWidth().heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
        Glyph(group.icon, tint = Color.Unspecified)
        Spacer(Modifier.width(IconGap))
        Column(Modifier.weight(1f)) {
            Text(group.name, style = DetailTitleStyle)
            service?.balance?.let { Text(it.label, style = NoteTextStyle) }
        }
        if (service != null) {
            RefreshBalanceButton(state, service)
            MoreButton("编辑${service.name}连接") { edit(Editor(ServiceMode.Connection, service)) }
        }
    }
    Column(Modifier.padding(start = NestedInset)) {
        for (item in group.models) {
            if (service == null) {
                Row(Modifier.heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.title, Modifier.weight(1f), style = RowTextStyle)
                    ItemMenu(state, item)
                }
            } else {
                val types = state.library.configs[item.id]?.modalities
                val label = types?.takeUnless { it == Modalities() }?.label.orEmpty()
                SettingsLink(state.library.displayName(item), label, state.library.modelIcon(item.id)) {
                    edit(Editor(ServiceMode.Model, service, item))
                }
            }
        }
        if (service != null) {
            Row(Modifier.fillMaxWidth().clickable { add(service) }
                .heightIn(min = ItemHeight), verticalAlignment = Alignment.CenterVertically) {
                Glyph(AppIcons.Plus)
                Spacer(Modifier.width(IconGap))
                Text("添加模型", style = RowTextStyle)
            }
        }
    }
}

@Composable
private fun ProviderPicker(back: () -> Unit, choose: (ChatService?) -> Unit) {
    var query by remember { mutableStateOf("") }
    DetailPage("添加模型服务", back) {
        SearchRow("搜索服务商", query, { query = it })
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val matches = ServicePreset.entries.filter {
                val terms = when (it) {
                    ServicePreset.OpenRouter -> "OpenRouter 聊天 生图 判别"
                    ServicePreset.OpenUncensored -> "OpenUncensored 聊天 生图"
                    ServicePreset.SiliconFlowCN, ServicePreset.SiliconFlowGlobal -> "${it.label} SiliconFlow 聊天"
                    else -> it.label
                }
                terms.contains(query.trim(), ignoreCase = true)
            }
            for (preset in matches) SettingsLink(preset.label, icon = serviceIcon(preset.label, preset.baseUrl)) {
                choose(preset.newService())
            }
            for (provider in DecisionProvider.entries) {
                if ("${provider.name} ${provider.protocol.label} 判别".contains(query.trim(), ignoreCase = true)) {
                    SettingsLink(provider.name, "判别模型", icon = serviceIcon(provider.name, provider.url)) {
                        choose(provider.service())
                    }
                }
            }
            val images = ServiceProtocol.Images.label
            val showImages = images.contains(query.trim(), ignoreCase = true) || "生图".contains(query.trim())
            if (showImages) SettingsLink(images, "/v1/images", icon = chatCompletionsIcon) {
                choose(ChatService.openAIImages())
            }
            if (matches.isNotEmpty() || showImages) GroupDivider()
            SettingsLink("自定义服务", "OpenAI / Decisions", icon = chatCompletionsIcon) { choose(null) }
        }
    }
}
