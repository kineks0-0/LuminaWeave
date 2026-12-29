package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.data.local.backup.*
import io.github.kineks0_0.luminaweave.domain.chat.Conversation
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.plugin.tavern.TavernCompatibility

internal fun AppState.backupOptions(groups: Collection<BackupGroup> = BackupGroup.entries): BackupSelection = groups.associateWith { group ->
    when (group) {
        BackupGroup.Preferences -> preferenceModules
        BackupGroup.Chats -> chats.associate { it.id.toString() to it.title }
        BackupGroup.Presets -> library.presets.associate { it.id to it.title }
        BackupGroup.Scripts -> mapOf("regex_script" to "全局正则", "tavern_scope" to "酒馆变量")
        BackupGroup.Plugins -> buildMap {
            plugins.installed.forEach { put(it.id, it.name) }
            if (plugins.frontendUpdated) put(TavernCompatibility.id, TavernCompatibility.name)
        }
        BackupGroup.Models -> buildMap {
            for (item in library.items) if (item.kind == Kind.Model) put(item.id, library.modelLabel(item.id).orEmpty())
            for (service in library.services.values) if (!library.hasModels(service.id)) {
                put(serviceOption(service.id), "${service.name} · 0 个模型")
            }
        }
        else -> library.items.filter { it.kind == group.kind }.associate { it.id to it.title }
    }
}.filterValues { it.isNotEmpty() }

internal class BackupTransfer(
    val source: DataBackup?,
    val options: BackupSelection,
    val fixed: BackupSelection = emptyMap(),
    val local: BackupSelection = emptyMap()
) {
    val singleChat get() = BackupGroup.Chats in fixed
    val initial = when {
        !singleChat -> options
        source == null -> emptyMap()
        else -> options.mapValues { (group, items) -> items - local[group].orEmpty().keys }.filterValues { it.isNotEmpty() }
    }
}

internal fun AppState.openTransfer(source: DataBackup? = null, chat: Conversation? = null, singleChat: Boolean = chat != null) {
    pendingBackup = when {
        !singleChat -> BackupTransfer(source, source?.options ?: backupOptions())
        chat != null -> {
            val fixed = mapOf(
                BackupGroup.Chats to mapOf(chat.id.toString() to chat.title),
                BackupGroup.Characters to mapOf(chat.role.id to chat.role.title)
            )
            val choices = backupOptions(listOf(BackupGroup.Personas, BackupGroup.Books, BackupGroup.Presets))
            BackupTransfer(null, choices, fixed)
        }
        else -> {
            val items = requireNotNull(source).options
            val local = backupOptions(items.keys - BackupGroup.Chats)
            val fixed = items.filter { (group, entries) ->
                group == BackupGroup.Chats || group == BackupGroup.Characters && entries.keys.none { it in local[group].orEmpty() }
            }
            BackupTransfer(source, items - fixed.keys, fixed, local)
        }
    }
    panel = Panel.DataTransfer
}
