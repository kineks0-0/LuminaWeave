package io.github.kineks0_0.luminaweave.data.local.plugin

import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.domain.plugin.PluginPackage
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility
import io.github.kineks0_0.luminaweave.domain.plugin.ViewChoice
import io.github.kineks0_0.luminaweave.domain.plugin.ViewSlot
import kotlinx.serialization.json.*

internal class SavedPlugins(
    val installed: List<PluginPackage>,
    val overrides: Map<Pair<String, Int>, Boolean>,
    val views: Map<Int, ViewChoice>,
    val scopes: Map<String, JsonObject>
)

internal suspend fun PluginDao.readPlugins(builtIns: List<PluginPackage>): SavedPlugins {
    val plugins = builtIns.toMutableList()
    for (row in plugins()) {
        val id = row.id
        val enabled = row.enabled
        val defaultEnabled = row.defaultEnabled == true
        val index = builtIns.indexOfFirst { it.id == id }
        if (index >= 0) {
            plugins[index] = builtIns[index].copy(enabled = enabled, defaultEnabled = defaultEnabled)
        } else if (row.manifest != null) {
            plugins.add(PluginPackage(row.manifest, row.script.orEmpty(), enabled, defaultEnabled))
        }
    }
    val overrides = mutableMapOf<Pair<String, Int>, Boolean>()
    for (row in pluginOverrides()) overrides[row.plugin to row.chat] = row.enabled
    val views = mutableMapOf<Int, ViewChoice>()
    for (row in pluginViews()) {
        val slot = ViewSlot.entries.firstOrNull { it.key == row.slot } ?: continue
        views[row.chat] = ViewChoice(row.plugin, slot)
    }
    val scopes = mutableMapOf<String, JsonObject>()
    for (row in scopes()) scopes[row.scope] = Json.parseToJsonElement(row.payload).jsonObject
    return SavedPlugins(plugins, overrides, views, scopes)
}

// 恢复内置脚本只删除更新包，保留全局开关。
internal suspend fun ChatStore.saveTavernFrontend(update: PluginPackage?) = writer.commit {
    if (update == null) plugins().deleteDeveloperPluginById(TavernCompatibility.id)
    else plugins().putDeveloperPlugin(DeveloperPluginRow(TavernCompatibility.id, update.manifest, update.script, false))
}

internal suspend fun ChatStore.saveTavernScopes(scopes: Map<String, JsonObject>) = writer.commit {
    for ((key, value) in scopes) {
        plugins().putTavernScope(TavernScopeRow(key, value.toString()))
    }
}

internal suspend fun ChatStore.savePlugin(plugin: PluginPackage) = writer.commit {
    val external = plugin.takeUnless { it.builtIn }
    plugins().upsertDeveloperPlugin(DeveloperPluginRow(plugin.id, external?.manifest, external?.script, plugin.enabled))
    plugins().putPluginSetting(PluginSettingRow(plugin.id, plugin.defaultEnabled))
}

internal suspend fun ChatStore.setChatPlugin(chat: Int, plugin: String, enabled: Boolean?) = writer.commit {
    if (enabled == null) plugins().deleteChatPluginByChatAndPlugin(chat, plugin)
    else plugins().putChatPlugin(ChatPluginRow(chat, plugin, enabled))
}

internal fun ChatStore.selectView(chat: Int, choice: ViewChoice?) {
    if (choice == null) writer.enqueue { plugins().deletePluginViewByChat(chat) }
    else writer.enqueue { plugins().putPluginView(PluginViewRow(chat, choice.pluginId, choice.slot.key)) }
}

internal suspend fun ChatStore.deletePlugin(id: String) = writer.commit {
    val dao = plugins()
    dao.deletePluginViewByPlugin(id)
    dao.deleteChatPluginByPlugin(id)
    dao.deletePluginSettingByPlugin(id)
    dao.deleteDeveloperPluginById(id)
}
