package io.github.kineks0_0.luminaweave.app

import androidx.compose.runtime.*
import io.github.kineks0_0.luminaweave.domain.llm.*
import kotlin.uuid.Uuid

internal data class ModelDraft(val model: ChatModel, val displayName: String = "", val edited: Boolean = false) {
    val title get() = displayName.ifBlank { defaultModelName(model.modelId) }
}

internal class ModelOptions(
    private val preset: ServicePreset?,
    private val catalog: Map<String, ListedModel>,
    private val listed: Map<String, ListedModel>,
    val imagesOnly: Boolean = false, val decisionsOnly: Boolean = false,
    private val previous: Map<String, ListedModel> = emptyMap()
) {
    // 刷新只展示本次返回的模型，已勾选但暂时缺失的 ID 仍沿用上次的能力。
    fun refreshed(models: List<ListedModel>) = ModelOptions(preset, catalog, models.associateBy { it.id },
        imagesOnly, decisionsOnly, previous + listed)

    fun missing(id: String) = id !in listed && (listed.isNotEmpty() || id in previous)

    val available get() = if (decisionsOnly) listed.keys.filter { id ->
        listed[id]?.output?.contains(Modality.Decisions) != false
    } else if (imagesOnly) listed.keys.filter { id ->
        Modality.Image in (listed[id]?.output ?: catalog[id]?.output).orEmpty()
    } else listed.keys

    val local by lazy {
        when {
            imagesOnly -> catalog.values.filter { it.modalities.supportsImage() }.map { it.id }
            decisionsOnly -> catalog.values.filter { it.modalities.decisions }.map { it.id }
            preset?.isSiliconFlow == true -> catalog.values.filter { it.modalities.chat }.map { it.id }
            else -> (preset?.models.orEmpty().map { it.id } + catalog.keys).distinct()
        }
    }

    fun details(id: String, saved: Modalities? = null): ListedModel {
        if (decisionsOnly) return ListedModel(id, output = setOf(Modality.Decisions))
        val official = preset?.models?.find { it.id == id }?.copy(outputLimit = preset.maxOutput)
        val info = (listed[id] ?: previous[id] ?: ListedModel(id)).withDefaults(catalog[id]).withDefaults(official)
        if (imagesOnly) {
            val declared = listed[id]?.input ?: saved?.takeIf { it.supportsImage() }?.input ?: info.input
            val defaults = setOf(Modality.Text, Modality.Image)
            val input = declared?.intersect(defaults)?.ifEmpty { null } ?: defaults
            return ListedModel(id, input = input, output = setOf(Modality.Image),
                maxReferences = info.maxReferences ?: saved?.maxReferences)
        }
        return if (info.capacity != null) info else info.copy(capacity = knownCapacity(id))
    }
}

// 以本地配置 ID 记住选用项，编辑模型 ID 或显示名时仍指向同一行。
internal class ModelBatch(private val serviceId: String) {
    var rows by mutableStateOf(emptyList<ModelDraft>())
        private set
    var selected by mutableStateOf<String?>(null)
        private set

    val chatChoice get() = rows.firstOrNull { it.model.id == selected && it.model.modalities.chat }
        ?: rows.firstOrNull { it.model.modalities.chat }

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
                info.outputLimit, estimated = info.capacity == null, modalities = info.modalities))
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
