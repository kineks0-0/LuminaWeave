package io.github.kineks0_0.luminaweave.data.local

import io.github.kineks0_0.luminaweave.domain.library.LibraryData
import io.github.kineks0_0.luminaweave.domain.library.LibraryItem
import io.github.kineks0_0.luminaweave.domain.llm.ChatModel
import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.Effort
import io.github.kineks0_0.luminaweave.domain.llm.EffortSupport
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.Thinking
import io.github.kineks0_0.luminaweave.platform.decodeServiceKey
import io.github.kineks0_0.luminaweave.platform.encodeServiceKey

internal suspend fun ModelDao.readModels(data: LibraryData) {
    for (row in models()) data.models[row.chat] = row.model
    for (row in services()) {
        val url = row.url
        data.services[row.id] = ChatService(row.id, row.name, url,
            decodeServiceKey(url, row.credential), row.requiresKey, protocol = ServiceProtocol.valueOf(row.protocol))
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
            row.maxInput, row.outputLimit, row.estimated == true, row.tokenizer)
    }
}

private suspend fun ModelDao.saveService(service: ChatService) {
    putService(ServiceRow(service.id, service.name, service.url,
        encodeServiceKey(service.url, service.key), service.requiresKey, service.protocol.name))
}

private suspend fun ModelDao.saveThinking(id: String, settings: Thinking) {
    putModelThinking(ModelThinkingRow(id,
        settings.configuredLevels.joinToString(",") { it.value }, settings.support != null, settings.support?.default?.value,
        settings.chat?.value, settings.compression?.value, settings.organization?.value, settings.title.value, settings.enabled))
}

internal fun ChatStore.assignMemoryModel(slot: Int, id: String?) {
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

internal fun ChatStore.configureModels(chat: Int?, selectedId: String, setDefault: Boolean, service: ChatService?,
                    models: List<Pair<LibraryItem, ChatModel?>>) {
    writer.writeTransaction {
        val dao = models()
        if (service != null) dao.saveService(service)
        for ((item, model) in models) {
            library().putLibrary(LibraryRow(item.id, item.kind.name, item.title))
            if (model == null) continue
            dao.putModelConfig(ModelConfigRow(model.id, model.serviceId, model.modelId, model.capacity, model.maxOutput, model.tokenizer))
            dao.putModelLimits(ModelLimitsRow(model.id, model.maxInput, model.outputLimit, model.estimated))
            dao.saveThinking(model.id, model.thinking)
        }
        if (chat != null) dao.putModelUse(ModelUseRow(chat, selectedId))
        if (setDefault) dao.putModelUse(ModelUseRow(0, selectedId))
    }
}
