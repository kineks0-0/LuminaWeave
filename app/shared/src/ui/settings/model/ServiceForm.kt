package io.github.kineks0_0.luminaweave.ui.settings.model

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.ModelBatch
import io.github.kineks0_0.luminaweave.app.ModelDraft
import io.github.kineks0_0.luminaweave.app.ModelOptions
import io.github.kineks0_0.luminaweave.app.navigation.Tab
import io.github.kineks0_0.luminaweave.data.remote.ModelCatalog
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.*
import io.github.kineks0_0.luminaweave.platform.encryptsServiceKeys
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.theme.*
import io.ktor.http.Url
import io.ktor.http.hostWithPort
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal enum class ServiceMode { Picker, NewService, Connection, Model }

@Composable
internal fun ServiceForm(
    state: AppState,
    service: ChatService? = state.editingService,
    model: ChatModel? = state.editingModel,
    mode: ServiceMode = ServiceMode.Picker,
    sources: ModelSources = rememberModelSources(state),
    back: (() -> Unit)? = null,
    editExit: ModelEditExit? = null,
    done: () -> Unit
) {
    val showConnection = mode != ServiceMode.Model || service?.needsKey == true
    val router = service?.preset == ServicePreset.OpenRouter && service.protocol in ServiceProtocol.chatProtocols
    var name by remember { mutableStateOf(service?.name.orEmpty()) }
    var protocol by remember { mutableStateOf(service?.protocol ?: ServiceProtocol.ChatCompletions) }
    var address by remember {
        mutableStateOf(if (service?.protocol == ServiceProtocol.Images) service.imageEndpoint else service?.url.orEmpty())
    }
    val imagesOnly = protocol == ServiceProtocol.Images
    val canUseImages = service == null || state.library.configs.values.none {
        it.serviceId == service.id && it.modalities.output != setOf(Modality.Image)
    }
    val canUseDecisions = service == null || state.library.configs.values.none {
        it.serviceId == service.id && it.modalities.output != setOf(Modality.Decisions)
    }
    val keyField = remember(service?.id) { TextFieldState(service?.key.orEmpty()) }
    val key = keyField.text.toString()
    val serviceId = remember { service?.id ?: Uuid.random().toString() }
    val url = serviceUrl(address)
    val provider = serviceIcon(name, url)
    val preset = ServicePreset.forUrl(url)
    var balanceRule by remember(service) { mutableStateOf(service?.balanceRule) }
    val builtInBalance = preset?.hasBuiltInBalance == true
    val editBalance = !builtInBalance || (service?.balanceRule != null && service.url == url)
    val rule = balanceRule.takeIf { editBalance }
    val requiresKey = preset != null || rule != null || (service?.needsKey == true && service.url == url)
    val target = if (!showConnection) service else url?.takeIf { rule?.valid != false }?.let {
        ChatService(serviceId, name.trim().ifEmpty { Url(it).host }, it, key.trim(),
            requiresKey = requiresKey || key.isNotBlank(), protocol = protocol, balanceRule = rule)
    }
    if (mode != ServiceMode.Connection) LaunchedEffect(state) { state.loadCatalog() }

    Column(verticalArrangement = Arrangement.spacedBy(RowPadding)) {
        if (mode == ServiceMode.Picker) PanelTitle(if (model == null) "添加模型服务" else "编辑模型", back)
        if (showConnection) {
            MenuSetting(if (router) "文本协议" else "接口协议", protocol.label) {
                val protocols = if (router) ServiceProtocol.chatProtocols else ServiceProtocol.entries
                for (option in protocols) {
                    if (option == ServiceProtocol.Images && !canUseImages || option.decisionOnly && !canUseDecisions) continue
                    Option(option.label, option == protocol) { protocol = option }
                }
            }
            if (!router) {
                AppTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Glyph(provider, tint = Color.Unspecified) },
                    label = { Text("服务名称") }, placeholder = { Text("默认使用主机名") })
                AppTextField(address, {
                    val trimmed = it.trim().trimEnd('/')
                    if (canUseImages && trimmed != trimmed.withoutImagePath()) protocol = ServiceProtocol.Images
                    address = it
                }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("服务地址") },
                    placeholder = { Text(if (imagesOnly) "https://api.example.com/v1/images" else "https://api.example.com/v1") }, isError = address.isNotBlank() && url == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (address.isNotBlank() && url == null) Text("请输入 HTTPS 地址，本机可用 HTTP", color = MaterialTheme.colorScheme.error)
            }
            SecureTextField(keyField, Modifier.fillMaxWidth(),
                label = { Text(if (requiresKey) "API 密钥" else "API 密钥（可选）") },
                textObfuscationMode = TextObfuscationMode.Hidden,
                shape = RoundedCornerShape(PanelRadius), colors = inputColors())
            if (url != null && service != null && key.isNotBlank() && key == service.key &&
                Url(url).hostWithPort != Url(service.url).hostWithPort) {
                Text("原密钥将用于新地址，请确认该地址可信", color = MaterialTheme.colorScheme.error, style = NoteTextStyle)
            }
            if (!encryptsServiceKeys) Text("桌面调试版会将密钥明文保存在本地数据库中", style = NoteTextStyle)
            if (service != null && state.library.configs.values.count { it.serviceId == service.id } > 1) {
                Text("同一服务的模型共用地址和密钥", style = NoteTextStyle)
            }
            if (editBalance) BalanceFields(rule, if (builtInBalance) "内置查询" else "不查询") { balanceRule = it }
            if (mode == ServiceMode.Connection) {
                if (target != null) ConnectionBalance(state, service, target)
                PrimaryButton({
                    state.updateService(target ?: return@PrimaryButton)
                    done()
                }, Modifier.fillMaxWidth().heightIn(min = ItemHeight), enabled = target != null && !target.needsKey) {
                    Text("保存", style = RowTextStyle, fontWeight = Title)
                }
                return@Column
            }
        }
        val catalog = state.catalog
        if (catalog == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val existing = state.library.configs.values.filter { it.serviceId == serviceId && it.id != model?.id }
            .mapTo(mutableSetOf()) { it.modelId }
        val source = remember(url, key, protocol, requiresKey, target != null, catalog) { sources.get(target, catalog) }
        if (model == null) {
            val batch = remember(url, protocol.takeUnless { router }) { ModelBatch(serviceId) }
            ModelBatchFields(state, target, source, batch, existing, mode == ServiceMode.NewService, done)
        } else {
            val title = state.library.item(model.id)?.title?.takeUnless { it == model.modelId }
            val initial = ModelDraft(model, title.orEmpty(), edited = true)
            fun save(draft: ModelDraft) {
                state.configureModel(draft.model.item(draft.displayName), target, draft.model)
                done()
            }
            var pending by remember { mutableStateOf<ModelDraft?>(null) }
            ModelEditor(initial, source, existing, state.library.tokenUnit,
                if (state.tab == Tab.Settings) "保存" else "保存并选用", editExit) { draft ->
                if (state.library.affectedUses(draft.model).isEmpty()) save(draft) else pending = draft
            }
            pending?.let { draft ->
                ConfirmModelChange(state, draft.model, { pending = null }) { save(draft) }
            }
        }
    }
}

@Composable
private fun ConnectionBalance(state: AppState, saved: ChatService?, target: ChatService) {
    val service = remember(saved, target.url, target.key, target.balanceRule) {
        saved?.takeIf { it.url == target.url && it.key == target.key && it.balanceRule == target.balanceRule } ?: target
    }
    val balance = service.balance ?: return
    if (balance.result == null && !balance.loading) {
        TextButton({ state.refreshBalance(service) }, Modifier.fillMaxWidth().heightIn(min = TouchTarget)) {
            Text("查询余额")
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(balance.label, Modifier.weight(1f), style = RowTextStyle)
            RefreshBalanceButton(state, service)
        }
    }
}

@Composable
private fun BalanceFields(rule: BalanceRule?, defaultLabel: String, change: (BalanceRule?) -> Unit) {
    val method = when (rule?.newApi) {
        true -> "New API"
        false -> "自定义"
        null -> defaultLabel
    }
    MenuSetting("余额查询", method) {
        Option(defaultLabel, rule == null) { change(null) }
        Option("New API", rule?.newApi == true) { if (rule?.newApi != true) change(BalanceRule(newApi = true)) }
        Option("自定义", rule?.newApi == false) { if (rule?.newApi != false) change(BalanceRule(newApi = false)) }
    }
    if (rule == null) return
    if (!rule.newApi) {
        AppTextField(rule.path, { change(rule.copy(path = it.trim())) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("查询路径") }, placeholder = { Text("/api/balance") },
            isError = rule.path.isNotEmpty() && !rule.validPath, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        if (rule.path.isNotEmpty() && !rule.validPath) {
            Text("请输入以 / 开头的站内路径", color = MaterialTheme.colorScheme.error, style = NoteTextStyle)
        }
        AppTextField(rule.keyField, { change(rule.copy(keyField = it.trim())) }, Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Key 剩余额度字段") }, placeholder = { Text("data.remaining") })
        AppTextField(rule.accountField, { change(rule.copy(accountField = it.trim())) }, Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("账户余额字段") }, placeholder = { Text("data.balance") })
        if (rule.keyField.isBlank() && rule.accountField.isBlank()) Text("至少填写一个额度字段", style = NoteTextStyle)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(IconGap)) {
        AppTextField(rule.unit, { change(rule.copy(unit = it.trim())) }, Modifier.weight(1f), singleLine = true,
            label = { Text("单位") }, placeholder = { Text("USD、CNY、点") })
        AppTextField(rule.multiplier, { change(rule.copy(multiplier = it.trim())) }, Modifier.weight(1f),
            singleLine = true, label = { Text("换算倍率") }, isError = !rule.validMultiplier,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
    if (!rule.validMultiplier) Text("换算倍率需大于 0", color = MaterialTheme.colorScheme.error, style = NoteTextStyle)
}

@Composable
internal fun rememberModelSources(state: AppState): ModelSources {
    val scope = rememberCoroutineScope()
    return remember(state) { ModelSources(state, scope) }
}

internal class ModelSources(private val state: AppState, private val scope: CoroutineScope) {
    private val sources = mutableMapOf<String, ModelSource>()

    fun get(service: ChatService?, catalog: ModelCatalog): ModelSource {
        var previousOptions: ModelOptions? = null
        if (service != null) {
            val cached = sources[service.id]
            val previous = cached?.service
            if (previous != null && previous.url == service.url && previous.key == service.key &&
                previous.needsKey == service.needsKey && cached.catalog === catalog) {
                if (previous.protocol == service.protocol) return cached
                if (service.preset == ServicePreset.OpenRouter && previous.includesImageCatalog && service.includesImageCatalog) {
                    // 按新协议重新获取列表，已选模型仍可查到原有能力。
                    previousOptions = cached.options.refreshed(emptyList())
                }
            }
        }
        return ModelSource(state, scope, service, catalog, previousOptions).also {
            if (service != null) sources[service.id] = it
        }
    }
}

internal class ModelSource(
    private val state: AppState, private val scope: CoroutineScope, val service: ChatService?, val catalog: ModelCatalog,
    previousOptions: ModelOptions?
) {
    val pending = mutableStateOf(emptySet<String>())
    val singleList by lazy { ModelListState() }
    val batchList by lazy { ModelListState() }
    val enabled get() = service != null && !service.needsKey

    var options by mutableStateOf(previousOptions ?: ModelOptions(service?.preset, service?.let { catalog.models(it.url) }.orEmpty(),
        emptyMap(), imagesOnly = service?.protocol == ServiceProtocol.Images, decisionsOnly = service?.protocol?.decisionOnly == true))
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var fetched by mutableStateOf(false)
        private set

    fun load(refresh: Boolean = false) {
        val target = service ?: return
        if (loading || (fetched && !refresh)) return
        loading = true
        error = null
        scope.launch { fetch(target) }
    }

    private suspend fun fetch(target: ChatService) {
        try {
            val models = state.listModels(target)
            options = options.refreshed(models)
            error = when {
                options.available.isEmpty() -> if (options.imagesOnly) "未识别到生图模型" else "没有可用模型"
                !target.includesImageCatalog -> null
                models.none { it.modalities.supportsImage() } -> "未获取到生图模型"
                target.preset == ServicePreset.OpenUncensored && models.none { it.modalities.chat } -> "未获取到聊天模型"
                models.none { it.modalities.chat || it.modalities.decisions } -> "未获取到聊天和判别模型"
                else -> null
            }
            fetched = error == null
        } catch (e: ChatFailure) {
            fetched = false
            options = options.refreshed(emptyList())
            error = e.hint
        } finally {
            loading = false
        }
    }
}

@Composable
internal fun ChooseModels(
    source: ModelSource, existing: Set<String>, initial: List<String>, single: Boolean, unit: TokenUnit,
    close: () -> Unit, selection: MutableState<Set<String>> = remember { mutableStateOf(initial.toSet()) },
    direct: Boolean = false, apply: (Set<String>) -> Unit
) {
    LaunchedEffect(source) {
        if (!single && selection.value.isEmpty()) source.batchList.onlySelected = false
        source.load()
    }
    ModelSelectionSheet(source, unit, existing, initial, single, close, selection, direct, apply)
}

internal fun ModelBatch.save(state: AppState, service: ChatService) {
    val id = chatChoice?.model?.id ?: selected ?: return
    state.configureModels(service, rows.map { it.model.item(it.displayName) to it.model }, id)
}

@Composable
private fun ModelBatchFields(
    state: AppState, target: ChatService?, source: ModelSource, batch: ModelBatch, existing: Set<String>,
    newService: Boolean, done: () -> Unit
) {
    var choosing by remember { mutableStateOf(false) }
    PrimaryButton({ choosing = true }, Modifier.fillMaxWidth().heightIn(min = ItemHeight), enabled = source.enabled) {
        Text("获取模型列表", style = RowTextStyle, fontWeight = Title)
    }
    if (newService) TextButton({
        state.updateService(target ?: return@TextButton)
        done()
    }, Modifier.fillMaxWidth().heightIn(min = TouchTarget), enabled = source.enabled) {
        Text("仅保存连接")
    }
    if (!choosing || target == null) return
    val back = { choosing = false }
    Dialog(back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ModelSelectionPage(state, source, existing, batch, back) {
            batch.save(state, target)
            done()
        }
    }
}

@Composable
private fun ModelSelectionPage(
    state: AppState, source: ModelSource, existing: Set<String>, batch: ModelBatch, back: () -> Unit, done: () -> Unit
) {
    val unit = state.library.tokenUnit
    var manual by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ModelDraft?>(null) }
    val drafts = remember(batch.rows) { batch.rows.associateBy { it.model.modelId } }
    val ids = drafts.keys
    fun select(chosen: Set<String>) = batch.applySelection(chosen, existing, source.options)
    LaunchedEffect(source) { source.load() }
    LaunchedEffect(source.options) {
        if (ids.isNotEmpty() && source.options.available.isNotEmpty()) select(ids)
    }
    Box(Modifier.fillMaxSize()) {
        DetailPage("选择模型", back, {
            TextButton({ manual = true }) { Text("手动添加") }
        }) {
            ModelChoices(source, unit, existing, ids, drafts = drafts, edit = { editing = it }, change = ::select)
            val choice = batch.chatChoice
            val chats = batch.rows.filter { it.model.modalities.chat }
            if (choice != null && chats.size > 1 && (state.tab != Tab.Settings || state.setsDefaultModel)) {
                MenuSetting(if (state.setsDefaultModel) "默认聊天模型" else "本次选用", choice.title) {
                    for (row in chats) Option(row.title, row == choice) { batch.select(row) }
                }
            }
            PrimaryButton(done, Modifier.padding(vertical = RowPadding).fillMaxWidth().heightIn(min = ItemHeight),
                enabled = ids.isNotEmpty()) {
                Text("完成添加（${ids.size}）", style = RowTextStyle, fontWeight = Title)
            }
        }
        DetailOverlay(editing) { draft ->
            val close = { editing = null }
            DetailPage("编辑模型", close) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = RowPadding),
                    verticalArrangement = Arrangement.spacedBy(RowPadding)) {
                    ModelEditor(draft, source, existing + (ids - draft.model.modelId), unit, "完成") {
                        batch.replace(it)
                        close()
                    }
                }
            }
        }
    }
    if (manual) ManualModels(existing + ids, { manual = false }) {
        select(ids + it)
        source.batchList.query = ""
        source.batchList.output = null
        source.batchList.onlySelected = true
        manual = false
    }
}
