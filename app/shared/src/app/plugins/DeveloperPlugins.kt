package io.github.kineks0_0.luminaweave.app.plugins

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.app.plugins.render.validateRenderNodes
import io.github.kineks0_0.luminaweave.app.plugins.request.composeRequest
import io.github.kineks0_0.luminaweave.app.plugins.request.replyImages
import io.github.kineks0_0.luminaweave.app.plugins.tavern.tavernPages
import io.github.kineks0_0.luminaweave.data.local.database.ChatStore
import io.github.kineks0_0.luminaweave.data.local.library.CardPermission
import io.github.kineks0_0.luminaweave.data.local.library.PresetPermission
import io.github.kineks0_0.luminaweave.data.local.plugin.*
import io.github.kineks0_0.luminaweave.data.local.render.PluginCacheStore
import io.github.kineks0_0.luminaweave.data.local.settings.preference
import io.github.kineks0_0.luminaweave.domain.chat.*
import io.github.kineks0_0.luminaweave.domain.plugin.*
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernItem
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernScript
import io.github.kineks0_0.luminaweave.sdk.HomePlugin
import io.github.kineks0_0.luminaweave.sdk.MemoryPlugin
import kotlinx.coroutines.*

internal class DeveloperPlugins(
    private val store: ChatStore?,
    private val events: MessageEvents,
    private val chats: List<Conversation>,
    private val scope: CoroutineScope
) {
    val native = NativeHost(this, store, chats, scope)
    private var bundled by mutableStateOf<PluginPackage?>(null)
    private var update by mutableStateOf<PluginPackage?>(null)
    val frontend get() = update ?: bundled
    // 旧版独立包只有网页入口，保留其网页识别规则，同时使用内置会话运行时。
    val tavernEngine get() = update?.takeIf { "onTavernRuntime" in it.script } ?: bundled
    val frontendUpdated get() = update != null

    suspend fun loadFrontend() {
        if (bundled == null) bundled = withContext(Dispatchers.IO) { readTavernFrontend() }
    }

    val installed = mutableStateListOf<PluginPackage>()
    val activationErrors = mutableStateMapOf<String, String>()
    private val overrides = mutableStateMapOf<Pair<String, Int>, Boolean>()
    private val runtimes = mutableStateMapOf<String, TimelinePlugin>()
    private val jobs = mutableMapOf<String, Job>()
    // 与预设的用法一致，0 存放应用选择，正数对应实际会话。
    private val choices = mutableStateMapOf<Int, ViewChoice>()

    fun selected(chat: Conversation? = null): SelectedView? {
        val choice = choices[chat?.id ?: 0] ?: return null
        val plugin = installed.find { it.id == choice.pluginId } ?: return null
        if (!plugin.enabled || choice.slot !in plugin.views) return null
        if (chat == null) {
            if (choice.slot != ViewSlot.Home || !plugin.allows(ReadRoles)) return null
        } else if (choice.slot == ViewSlot.Home || !active(plugin, chat) || !plugin.allows(ReadMessage)) return null
        return SelectedView(plugin, choice.slot)
    }

    fun prompt(chat: Conversation) = selected(chat)?.plugin?.localPrompt

    var tavernEnabled by mutableStateOf(true)
        private set

    var tavernHelper by mutableStateOf(true)
        private set

    fun enableTavernHelper(enabled: Boolean) {
        tavernHelper = enabled
        store?.preference("tavernHelper", enabled)
    }

    fun enableTavern(enabled: Boolean) {
        tavernEnabled = enabled
        store?.preference("tavernEnabled", enabled)
        PluginLog.write(TavernCompatibility.name, if (enabled) "全局启用" else "全局停用")
    }

    val chatPlugins get() = installed.filter { it.supportsChats && it.enabled }

    private val chatAgentKey = "host:chatAgent"
    fun agentOverride(chat: Conversation) = overrides[chatAgentKey to chat.id]

    suspend fun setAgentOverride(chat: Conversation, value: Boolean?) = withContext(NonCancellable) {
        if (chat !in chats || store?.setChatPlugin(chat.id, chatAgentKey, value) == false) return@withContext
        val key = chatAgentKey to chat.id
        if (value == null) overrides.remove(key) else overrides[key] = value
    }

    private val scriptPermissions = mutableStateMapOf<String, Boolean>()
    fun cardPermission(roleId: String) = scriptPermissions[CardPermission + roleId] ?: true

    fun presetPermission(id: String) = scriptPermissions[PresetPermission + id] ?: true

    fun allowPresetScripts(id: String, enabled: Boolean) {
        store?.preference(PresetPermission + id, enabled)
        scriptPermissions[PresetPermission + id] = enabled
    }

    fun allowCardScripts(roleId: String, enabled: Boolean) {
        store?.preference(CardPermission + roleId, enabled)
        applyCardPermission(roleId, enabled)
    }

    fun applyCardPermission(roleId: String, enabled: Boolean) {
        scriptPermissions[CardPermission + roleId] = enabled
    }

    fun itemEnabled(chat: Conversation, item: TavernItem) = overrides[item.key(chat.preset.id) to chat.id] ?: item.enabled

    fun scriptEnabled(chat: Conversation, script: TavernScript) =
        (if (script.preset) presetPermission(chat.preset.id) else cardPermission(chat.role.id)) &&
            itemEnabled(chat, script) && script.parents.all { itemEnabled(chat, it) }

    suspend fun setScriptEnabled(chat: Conversation, script: TavernItem, enabled: Boolean) {
        val override = enabled.takeIf { it != script.enabled }
        val key = script.key(chat.preset.id) to chat.id
        if (store?.setChatPlugin(chat.id, key.first, override) == false) return
        if (override == null) overrides.remove(key) else overrides[key] = override
    }

    fun cache(pluginId: String, chatId: Int = 0) = store?.let { PluginCacheStore(it.writer, pluginId, chatId) }

    fun mvuEnabled(chat: Conversation) = "luminaweave.mvu" in enabledNative(chat)

    fun enabledNative(chat: Conversation): Set<String> {
        val ids = mutableSetOf<String>()
        if (tavernEnabled) ids.add(TavernCompatibility.id)
        for (plugin in installed) {
            if (plugin.native == null || !plugin.enabled) continue
            val enabled = when (plugin.native) {
                is HomePlugin -> selected()?.plugin === plugin
                is MemoryPlugin -> native.provider(chat) === plugin.native
                else -> overrideFor(plugin, chat) ?: plugin.defaultEnabled
            }
            if (enabled) ids.add(plugin.id)
        }
        for (id in nativeOrder.asReversed()) if (id in ids) ids.addAll(requirements.getValue(id))
        return nativeOrder.filterTo(linkedSetOf()) { it in ids }
    }

    fun features(chat: Conversation): ChatFeatures {
        val enabled = enabledNative(chat)
        val block = openUI?.takeIf { it.id in enabled }
        val settings = block?.let { native.storage(it.id) }
        val level = settings?.openUILevel ?: OpenUILevel.Off
        return ChatFeatures(
            scanAfterRegex = tavernEnabled || chatPlugins.any {
                it.scanAfterRegex && it.allows(ComposePrompt) && active(it, chat)
            },
            tavern = tavernEnabled, frontend = frontend, mvu = "luminaweave.mvu" in enabled,
            separateMvu = native.storage("luminaweave.mvu").get("separate:${chat.preset.id}") == "true",
            renderers = chatPlugins.filter { it.renderNodes.isNotEmpty() && active(it, chat) },
            markdown = block, uiLevel = level, agentOverride = agentOverride(chat),
            compactBlocks = chatPlugins.mapNotNull { plugin ->
                plugin.compactBlock?.takeIf { active(plugin, chat) }?.let { plugin.id to it }
            }.toMap(),
            uiModel = if (level.question != null) settings?.get("model:judge")?.takeIf { it.isNotBlank() } else null
        )
    }

    fun select(chat: Conversation?, view: SelectedView?) {
        val id = chat?.id ?: 0
        if (view == null) choices.remove(id)
        else {
            require((chat == null) == (view.slot == ViewSlot.Home) && view.slot in view.plugin.views)
            choices[id] = ViewChoice(view.plugin.id, view.slot)
        }
        store?.selectView(id, choices[id])
    }

    fun runtime(plugin: PluginPackage) = runtimes[plugin.id]
    fun overrideFor(plugin: PluginPackage, chat: Conversation) = overrides[plugin.id to chat.id]
    fun active(plugin: PluginPackage, chat: Conversation) = if (plugin.native != null)
        plugin.supportsChats && plugin.id in enabledNative(chat)
    else plugin.enabled && plugin.supportsChats && (overrideFor(plugin, chat) ?: plugin.defaultEnabled)

    fun restore(saved: ChatStore.Saved) {
        native.restore(saved)
        tavernEnabled = saved.tavernEnabled
        tavernHelper = saved.tavernHelper
        update = saved.plugins.firstOrNull { it.tavernPages }
        overrides.clear()
        choices.clear()
        installed.clear()
        installed.addAll(saved.plugins.filterNot { it.tavernPages })
        overrides.putAll(saved.pluginOverrides)
        scriptPermissions.clear()
        scriptPermissions.putAll(saved.scriptPermissions)
        choices.putAll(saved.views)
        for (plugin in installed) restart(plugin)
        chats.firstOrNull()?.let(::open)
    }

    private fun stop(id: String) {
        jobs.remove(id)?.cancel()
        runtimes.remove(id)
    }

    private fun restart(plugin: PluginPackage) {
        PluginLog.write(plugin.name, if (plugin.enabled) "启动插件 ${plugin.version}" else "插件已停用")
        stop(plugin.id)
        if (!plugin.enabled || plugin.native != null) return
        val runtime = if (plugin.supportsChats && EditEvents in plugin.declarations) TimelinePlugin(plugin) else null
        if (runtime != null) runtimes[plugin.id] = runtime
        jobs[plugin.id] = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (plugin.scope != "session") launch {
                try {
                    plugin.activate()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    activationErrors[plugin.id] = e.message ?: "应用插件启动失败。"
                }
            }
            runtime?.listen(events) { id -> chats.find { it.id == id && active(plugin, it) } }
        }
        if (runtime != null) for (chat in chats) if (active(plugin, chat)) runtime.session(chat.id, "activate")
    }

    fun open(chat: Conversation) {
        for (plugin in installed) if (active(plugin, chat)) runtime(plugin)?.session(chat.id, "open")
    }

    fun copyChat(source: Int, target: Int) {
        choices[source]?.let { choices[target] = it }
        for ((key, enabled) in overrides.filterKeys { it.second == source }) {
            overrides[key.first to target] = enabled
        }
        if (store == null) native.copyChat(source, target)
    }

    fun forget(chatId: Int) {
        native.forget(chatId)
        choices.remove(chatId)
        overrides.keys.removeAll { it.second == chatId }
        for (plugin in installed) {
            runtime(plugin)?.forget(chatId)
        }
    }

    suspend fun restoreFrontend() = setFrontend(null)

    private suspend fun setFrontend(candidate: PluginPackage?) = withContext(NonCancellable) {
        check(store?.saveTavernFrontend(candidate) != false) { "无法保存酒馆网页适配包。" }
        update = candidate
        PluginLog.write(TavernCompatibility.name, "使用网页适配包 ${frontend?.version}")
    }

    /** 安装时仅用示例数据试运行，更新沿用已保存的开关。 */
    suspend fun install(candidate: PluginPackage) {
        if (candidate.renderNodes.isNotEmpty()) candidate.validateRenderNodes()
        if (candidate.tavernPages) {
            val sample = "出发。<div>船票</div>抵达。"
            val pages = candidate.tavernPages(sample, "试运行")
            require(pages.singleOrNull()?.range?.let { sample.substring(it) } == "<div>船票</div>") {
                "酒馆网页适配包未正确识别示例页面。"
            }
            return setFrontend(candidate)
        }
        require(!candidate.builtIn) { "不能覆盖内置插件。" }
        if (candidate.scope != "session") candidate.activate()
        if (candidate.supportsChats) {
            val sample = MessageEdited(1, 1, 1, false)
            if (candidate.allows(ReplyEvents)) candidate.replyImages(1, "角色抵达东岸码头。", 1, emptyList(), emptyList())
            if ((!candidate.scanAfterRegex && !candidate.allows(ReplyEvents) && candidate.views.isEmpty() && candidate.requests.isEmpty() && candidate.renderNodes.isEmpty()) ||
                EditEvents in candidate.declarations) {
                candidate.timelineTitle(sample, "角色抵达东岸码头。", false, preview = true)
            }
            for (id in candidate.requests.keys) candidate.composeRequest(id, "东岸码头")
            for (reason in candidate.sessionEvents) candidate.requestUpdates(1, false, reason, listOf(sample))
        }
        for (slot in candidate.views.keys) {
            val view = SelectedView(candidate, slot)
            view.render(mapOf("current" to "角色"), "角色抵达东岸码头。")
        }
        val current = installed.find { it.id == candidate.id }
        save(candidate.copy(enabled = current?.enabled == true, defaultEnabled = current?.defaultEnabled == true))
    }

    suspend fun enable(plugin: PluginPackage, enabled: Boolean) {
        if (plugin.tavernPages) enableTavern(enabled) else save(plugin.copy(enabled = enabled))
    }

    suspend fun setDefault(plugin: PluginPackage, enabled: Boolean) = save(plugin.copy(defaultEnabled = enabled))

    suspend fun setOverride(plugin: PluginPackage, chat: Conversation, enabled: Boolean?) = withContext(NonCancellable) {
        require(!plugin.tavernPages && plugin.supportsChats && chat in chats)
        if (store?.setChatPlugin(chat.id, plugin.id, enabled) == false) return@withContext
        val key = plugin.id to chat.id
        val wasActive = active(plugin, chat)
        if (enabled == null) overrides.remove(key) else overrides[key] = enabled
        PluginLog.write(plugin.name, "会话 ${chat.id} " + if (active(plugin, chat)) "启用" else "停用")
        if (!active(plugin, chat)) runtime(plugin)?.forget(chat.id)
        else if (!wasActive) runtime(plugin)?.session(chat.id, "activate")
        Unit
    }

    // 离开设置页也要完成已提交的变更，保持内存和数据库一致。
    private suspend fun save(plugin: PluginPackage) = withContext(NonCancellable) {
        check(store?.savePlugin(plugin) != false) { "无法保存插件。" }
        val index = installed.indexOfFirst { it.id == plugin.id }
        if (index < 0) installed.add(plugin) else installed[index] = plugin
        activationErrors.remove(plugin.id)
        restart(plugin)
    }

    suspend fun uninstall(plugin: PluginPackage) = withContext(NonCancellable) {
        require(!plugin.builtIn) { "内置插件只能停用。" }
        check(store?.deletePlugin(plugin.id) != false) { "无法卸载插件。" }
        stop(plugin.id)
        PluginLog.write(plugin.name, "已卸载")
        overrides.keys.removeAll { it.first == plugin.id }
        choices.entries.removeAll { it.value.pluginId == plugin.id }
        activationErrors.remove(plugin.id)
        installed.remove(plugin)
    }
}
