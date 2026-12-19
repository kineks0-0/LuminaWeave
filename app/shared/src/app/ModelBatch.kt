package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlin.uuid.Uuid

internal data class ModelDraft(val model: ChatModel, val displayName: String = "", val edited: Boolean = false) {
    val title get() = displayName.ifBlank { model.modelId }
}

internal class ModelOptions(
    private val preset: ServicePreset?,
    private val catalog: Map<String, ListedModel>,
    private val listed: Map<String, ListedModel>
) {
    val available get() = listed.keys.ifEmpty { preset?.models.orEmpty().map { it.id } }

    fun details(id: String): ListedModel {
        val official = preset?.models?.find { it.id == id }?.copy(outputLimit = preset.maxOutput)
        val info = (listed[id] ?: ListedModel(id)).withDefaults(catalog[id]).withDefaults(official)
        return if (info.capacity != null) info else info.copy(capacity = knownCapacity(id))
    }
}

// 以本地配置 ID 记住选用项，编辑模型 ID 或显示名时仍指向同一行。
internal class ModelBatch(private val serviceId: String) {
    var rows by mutableStateOf(emptyList<ModelDraft>())
        private set
    var selected by mutableStateOf<String?>(null)
        private set

    fun select(row: ModelDraft) { selected = row.model.id }

    fun applySelection(ids: Iterable<String>, existing: Set<String>, options: ModelOptions) {
        val previous = rows.associateBy { it.model.modelId }
        rows = ids.map { it.trim() }.distinct().filter { it.isNotEmpty() && it !in existing }.map { id ->
            val draft = previous[id]
            if (draft?.edited == true) return@map draft
            val info = options.details(id)
            val capacity = info.capacity ?: EstimatedCapacity
            ModelDraft(ChatModel(draft?.model?.id ?: Uuid.random().toString(), serviceId, id, capacity,
                recommendedOutput(capacity, info.outputLimit), info.initialThinking(), info.maxInput,
                info.outputLimit, estimated = info.capacity == null))
        }
        if (rows.none { it.model.id == selected }) selected = rows.firstOrNull()?.model?.id
    }

    fun replace(draft: ModelDraft) {
        rows = rows.map { if (it.model.id == draft.model.id) draft else it }
    }

    fun remove(draft: ModelDraft) {
        rows = rows - draft
        if (selected == draft.model.id) selected = rows.firstOrNull()?.model?.id
    }
}
