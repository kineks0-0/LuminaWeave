package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.ListedModel
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import kotlinx.serialization.json.*
import kotlin.io.encoding.Base64

internal fun openRouterOutput(row: JsonObject, declared: Set<Modality>?, protocol: ServiceProtocol): Set<Modality> {
    val endpoints = row["endpoints"] as? JsonArray
    fun serves(api: ServiceProtocol) = endpoints == null || JsonPrimitive("/api/v1/${api.path}") in endpoints
    return buildSet {
        if (Modality.Text in declared.orEmpty() && serves(protocol)) add(Modality.Text)
        if (Modality.Decisions in declared.orEmpty() && serves(ServiceProtocol.Decisions)) add(Modality.Decisions)
    }
}

internal fun openRouterImages(body: String): Map<String, ListedModel> =
    Json.parseToJsonElement(body).jsonObject.getValue("data").jsonArray.associate { item ->
        val row = item.jsonObject
        val id = row.getValue("id").jsonPrimitive.content
        val architecture = row.getValue("architecture").jsonObject
        val refs = (row["supported_parameters"] as? JsonObject)?.get("input_references") as? JsonObject
        val required = (refs?.get("min")?.jsonPrimitive?.intOrNull ?: 0) > 0
        val input = if (required) setOf(Modality.Image) else architecture["input_modalities"].modelModalities()
        id to ListedModel(id, input = input, output = setOf(Modality.Image),
            maxReferences = refs?.get("max")?.jsonPrimitive?.intOrNull)
    }

internal fun openRouterImageRequest(model: String, prompt: String, references: List<ByteArray>) = buildJsonObject {
    put("model", model)
    put("prompt", prompt)
    if (references.isNotEmpty()) putJsonArray("input_references") {
        for (image in references) addJsonObject {
            put("type", "image_url")
            putJsonObject("image_url") {
                put("url", "data:image/png;base64," + Base64.encode(image))
            }
        }
    }
}.toString()
