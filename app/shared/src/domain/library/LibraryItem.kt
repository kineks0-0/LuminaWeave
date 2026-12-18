package io.github.kineks0_0.luminaweave.domain.library

import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel

internal enum class Kind(val label: String) {
    Character("角色"), Persona("身份"), Book("世界书"), Model("模型")
}

internal data class LibraryItem(val id: String, val kind: Kind, val title: String) {
    val requiresReplacementWhenUsed get() = kind == Kind.Character || kind == Kind.Persona
}

internal val Role.item get() = LibraryItem(id, Kind.Character, title)
internal fun ChatModel.item(displayName: String) = LibraryItem(id, Kind.Model, displayName.trim().ifEmpty { modelId })
internal val demoModel = LibraryItem("local:demo", Kind.Model, "模拟模型")
