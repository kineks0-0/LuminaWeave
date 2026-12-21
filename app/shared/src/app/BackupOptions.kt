package io.github.kineks0_0.luminaweave.app

import io.github.kineks0_0.luminaweave.data.local.*
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.plugin.TavernCompatibility

internal fun AppState.backupOptions(): BackupSelection = BackupGroup.entries.associateWith { group ->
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
