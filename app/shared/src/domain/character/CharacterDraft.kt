package io.github.kineks0_0.luminaweave.domain.character

import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.domain.worldbook.WorldBook
import kotlin.uuid.Uuid

internal data class ArtReferences(val pictures: List<LibraryImage> = emptyList(), val fallback: Boolean = false) {
    fun available(role: Role) = (listOfNotNull(role.avatar) + pictures).distinct()
    fun selected(role: Role) = if (pictures.isEmpty() && fallback) listOfNotNull(role.avatar) else pictures
}

internal data class CharacterDraft(
    val role: Role = Role(Uuid.random().toString(), ""),
    val linkedBooks: List<String> = emptyList(),
    val bundledBook: WorldBook? = null,
    val includeBook: Boolean = true,
    val importWarning: String? = null,
    val artReferences: ArtReferences? = null,
    val allowCardScripts: Boolean? = null,
    // 新建角色配置 MVU 路径也会写入扩展字段，来源以创建草稿时为准。
    val fromCard: Boolean = role.originalJson != null
) {
    val book get() = bundledBook?.takeIf { includeBook }
    val bookIds get() = listOfNotNull(book?.id) + linkedBooks

    fun overwrite(previous: Role) = copy(role = role.copy(
        id = previous.id, title = previous.title, avatar = role.avatar ?: previous.avatar,
        openingIds = role.openings.indices.map { previous.openingIds.getOrNull(it) ?: -1 }
    ))

    fun withOpening(text: String, index: Int = role.defaultOpening): CharacterDraft {
        val openings = role.openings.toMutableList()
        openings[index] = text
        return copy(role = role.copy(openings = openings))
    }

    fun addOpening() = copy(role = role.copy(
        openings = role.openings + "", openingIds = role.openingIds + -1, defaultOpening = role.openings.size
    ))

    fun removeOpening(index: Int): CharacterDraft {
        if (role.openings.size == 1) return withOpening("")
        val texts = role.openings.toMutableList().apply { removeAt(index) }
        val ids = role.openingIds.toMutableList().apply { removeAt(index) }
        val selected = if (index < role.defaultOpening) role.defaultOpening - 1 else role.defaultOpening.coerceAtMost(texts.lastIndex)
        return copy(role = role.copy(openings = texts, openingIds = ids, defaultOpening = selected))
    }

    /** 只给新增或已开始且正文变更的开场分配新 ID。编号不复用仍有关联剧情的旧版本。 */
    fun versioned(previous: Role?, used: Set<Int>): Role {
        if (previous == null) return role.copy(openingIds = role.openings.indices.toList())
        var next = maxOf(previous.openingIds.max(), used.maxOrNull() ?: -1) + 1
        val ids = role.openings.mapIndexed { index, text ->
            val id = role.openingIds.getOrNull(index) ?: -1
            val old = previous.openingIds.indexOf(id)
            if (old < 0 || (id in used && previous.openings[old] != text)) next++ else id
        }
        return role.copy(openingIds = ids)
    }
}
