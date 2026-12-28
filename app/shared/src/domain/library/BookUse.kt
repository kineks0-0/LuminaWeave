package io.github.kineks0_0.luminaweave.domain.library

import io.github.kineks0_0.luminaweave.domain.chat.Conversation

/** 关联和停用分别保存。恢复时只解除停用，重新按当时的身份和其他来源判断。 */
internal data class ChatBooks(
    val linked: List<String> = emptyList(),
    val disabled: Set<String> = emptySet()
) {
    fun setEnabled(id: String, enabled: Boolean) =
        copy(disabled = if (enabled) disabled - id else disabled + id)
}

internal enum class BookSource(val label: String) {
    Global("全局"), Character("角色"), Persona("身份"), Chat("会话")
}

internal data class BookUse(val id: String, val sources: Set<BookSource>, val disabled: Boolean) {
    val label get() = sources.joinToString("、") { it.label }
}

/** 保留首次关联的位置，合并其余来源。回到旧节点或重新生成时，由调用方传入该路径的身份。 */
internal fun LibraryData.bookUses(chat: Conversation, personaId: String? = persona(chat)): List<BookUse> {
    val selection = chatBooks[chat.id] ?: ChatBooks()
    val sources = linkedMapOf<String, MutableSet<BookSource>>()
    fun include(id: String, source: BookSource) {
        sources.getOrPut(id) { linkedSetOf() }.add(source)
    }

    for (id in globalBooks) include(id, BookSource.Global)
    for ((role, id) in books) if (role.id == chat.role.id) include(id, BookSource.Character)
    for (id in personaBooks[personaId].orEmpty()) include(id, BookSource.Persona)
    for (id in selection.linked) include(id, BookSource.Chat)
    // 身份切换后可能暂时没有适用来源，仍要让用户能在本会话恢复该书。
    for (id in selection.disabled) if (id !in sources) sources[id] = linkedSetOf()
    return sources.map { (id, origins) -> BookUse(id, origins, id in selection.disabled) }
}
