package io.github.kineks0_0.luminaweave.data.local.model

import io.github.kineks0_0.luminaweave.data.local.art.legacyKey
import io.github.kineks0_0.luminaweave.data.local.art.serviceUrl
import io.github.kineks0_0.luminaweave.data.local.database.*
import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.library.ImageModel
import io.github.kineks0_0.luminaweave.domain.library.item
import io.github.kineks0_0.luminaweave.domain.llm.Modalities
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.EstimatedCapacity
import io.github.kineks0_0.luminaweave.domain.llm.recommendedOutput
import io.github.kineks0_0.luminaweave.domain.llm.serviceUrl
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.BalanceRule
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.EffortSupport
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.Thinking
import io.github.kineks0_0.luminaweave.platform.decodeServiceKey
import io.github.kineks0_0.luminaweave.platform.encodeServiceKey

internal suspend fun ModelDao.readModels(data: LibraryData) {
    for (row in models()) data.models[row.chat] = row.model
    for (row in services()) {
        val url = row.url
        // 旧版 OpenRouter 预设仅提供判别，沿用同一服务和密钥。
        val protocol = if (url == ServicePreset.OpenRouter.baseUrl && row.protocol == ServiceProtocol.Decisions.name)
            ServiceProtocol.ChatCompletions else ServiceProtocol.valueOf(row.protocol)
        data.services[row.id] = ChatService(row.id, row.name, url,
            lazy { decodeServiceKey(url, row.credential) }, row.requiresKey, protocol = protocol,
            balanceRule = BalanceRule.decode(row.balanceRule))
    }
    for (row in modelSettings()) {
        val service = row.service
        val model = row.model
        val preset = data.services[service]?.preset?.models?.find { entry -> entry.id == model }
        val thinking = if (row.levels == null) Thinking(preset?.effort) else {
            fun effort(level: String?) = level?.let(Effort::from)
            val levels = row.levels.split(',').mapNotNull(Effort::from)
            val detected = row.detected == true
            Thinking(if (detected) EffortSupport(levels, effort(row.defaultLevel)) else null,
                if (detected) emptyList() else levels, effort(row.chat), effort(row.compression), effort(row.organization), effort(row.title) ?: Effort.None,
                enabled = row.enabled ?: levels.isNotEmpty())
        }
        data.configs[row.id] = ChatModel(row.id, service, model, row.capacity, row.maxOutput, thinking,
            row.maxInput, row.outputLimit, row.estimated == true, row.tokenizer, Modalities.decode(row.modalities),
            row.generation?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap()))
    }
    for (slot in data.invalidModelUses()) {
        data.models.remove(slot)
        deleteModelUseByChat(slot)
    }
}

private fun ChatModel.row() = ModelConfigRow(id, serviceId, modelId, capacity, maxOutput, tokenizer,
    modalities.encode(), generation.takeIf { it.isNotEmpty() }?.toString())

// 旧版独立配置和旧备份在恢复事务中只转换一次，沿用已有服务时保留其聊天协议和密钥。
internal suspend fun ChatDatabase.migrateImageModel(data: LibraryData) {
    val legacy = art().record("service") ?: return
    val fields = Json.parseToJsonElement(legacy.payload).jsonObject
    val name = fields["model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return
    val serviceId = fields["service"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val service = if (serviceId.isNotEmpty()) data.services[serviceId] ?: return else {
        val original = legacy.serviceUrl()
        val url = serviceUrl(original) ?: return
        val key = art().legacyKey(original)
        data.services.values.firstOrNull { it.url == url && it.key == key && !it.needsKey }
            ?: ChatService(Uuid.random().toString(), "生图服务", url, key, protocol = ServiceProtocol.Images).also {
                data.services[it.id] = it
                models().saveService(it)
            }
    }
    val previous = data.configs.values.find { it.serviceId == service.id && it.modelId == name }
    val types = Modalities(setOf(Modality.Text, Modality.Image), previous?.modalities?.output.orEmpty() + Modality.Image)
    val model = if (previous != null) previous.copy(modalities = types.copy(input = types.input + previous.modalities.input))
    else ChatModel(Uuid.random().toString(), service.id, name, EstimatedCapacity,
        recommendedOutput(EstimatedCapacity, null), estimated = true, modalities = types).also {
        val item = it.item(name)
        data.items.add(item)
        library().putLibrary(LibraryRow(item.id, item.kind.name, item.title))
    }
    data.configs[model.id] = model
    models().putModelConfig(model.row())
    data.models[ImageModel] = model.id
    models().putModelUse(ModelUseRow(ImageModel, model.id))
    art().remove("service")
    art().remove("key")
}

private suspend fun ModelDao.saveService(service: ChatService) {
    putService(ServiceRow(service.id, service.name, service.url,
        encodeServiceKey(service.url, service.key), service.requiresKey, service.protocol.name, service.balanceRule?.encode()))
}

private suspend fun ModelDao.saveThinking(id: String, settings: Thinking) {
    putModelThinking(ModelThinkingRow(id,
        settings.configuredLevels.joinToString(",") { it.value }, settings.support != null, settings.support?.default?.value,
        settings.chat?.value, settings.compression?.value, settings.organization?.value, settings.title.value, settings.enabled))
}

internal fun ChatStore.assignTaskModel(slot: Int, id: String?) {
    if (id == null) writer.enqueue { models().deleteModelUseByChat(slot) }
    else writer.enqueue { models().putModelUse(ModelUseRow(slot, id)) }
}

internal fun ChatStore.updateService(service: ChatService) {
    writer.enqueue { models().saveService(service) }
}

internal suspend fun ChatStore.deleteService(id: String) = writer.commit { models().deleteService(id) }

internal fun ChatStore.updateThinking(id: String, settings: Thinking) {
    writer.enqueue { models().saveThinking(id, settings) }
}

internal suspend fun ChatStore.saveCatalog(data: String) = writer.commit {
    models().putModelCatalog(ModelCatalogRow(1, data))
}

private suspend fun ChatDatabase.saveModel(item: LibraryItem, model: ChatModel?) {
    library().putLibrary(LibraryRow(item.id, item.kind.name, item.title))
    if (model == null) return
    val dao = models()
    dao.putModelConfig(model.row())
    dao.putModelLimits(ModelLimitsRow(model.id, model.maxInput, model.outputLimit, model.estimated))
    dao.saveThinking(model.id, model.thinking)
}

internal suspend fun ChatStore.editModel(item: LibraryItem, model: ChatModel, removed: Set<Int>) = writer.commit {
    saveModel(item, model)
    for (slot in removed) models().deleteModelUseByChat(slot)
}

internal fun ChatStore.configureModels(assignments: Map<Int, String?>, service: ChatService?,
                    models: List<Pair<LibraryItem, ChatModel?>>) {
    writer.writeTransaction {
        val dao = models()
        if (service != null) dao.saveService(service)
        for ((item, model) in models) saveModel(item, model)
        for ((slot, id) in assignments) {
            if (id == null) dao.deleteModelUseByChat(slot) else dao.putModelUse(ModelUseRow(slot, id))
        }
    }
}
