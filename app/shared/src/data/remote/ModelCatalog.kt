package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.ListedModel
import io.github.kineks0_0.luminaweave.domain.llm.Modality
import io.github.kineks0_0.luminaweave.resources.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream

// 使用专用 SDK 的供应商在 Models.dev 中可能没有 api 字段。
private val endpoints = mapOf(
    "openai" to "https://api.openai.com/v1",
    "anthropic" to "https://api.anthropic.com/v1",
    "google" to "https://generativelanguage.googleapis.com/v1beta/openai",
    "mistral" to "https://api.mistral.ai/v1",
    "xai" to "https://api.x.ai/v1",
    "groq" to "https://api.groq.com/openai/v1",
    "deepinfra" to "https://api.deepinfra.com/v1/openai",
    "cerebras" to "https://api.cerebras.ai/v1",
    "togetherai" to "https://api.together.xyz/v1",
    "perplexity" to "https://api.perplexity.ai"
)

private fun String.catalogKey() = trimEnd('/').removeSuffix("/v1")

internal fun JsonElement?.modelModalities() = (this as? JsonArray)?.let { values ->
    Modality.parse(values.mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
}

internal class ModelCatalog(data: String) {
    private val providers = mutableMapOf<String, MutableMap<String, ListedModel>>()

    init {
        for (line in data.lineSequence()) {
            if (line.isBlank()) continue
            val fields = line.split('\t')
            // 旧版目录只有推理和识图标志。
            val legacy = if ('i' in fields[5]) setOf(Modality.Text, Modality.Image) else null
            val model = ListedModel(fields[1], fields[2].toIntOrNull(), maxInput = fields[3].toIntOrNull(),
                outputLimit = fields[4].toIntOrNull(), reasoning = 'r' in fields[5],
                input = fields.getOrNull(6)?.let { Modality.parse(it.split(',')) } ?: legacy,
                output = fields.getOrNull(7)?.let { Modality.parse(it.split(',')) })
            providers.getOrPut(fields[0]) { mutableMapOf() }[model.id] = model
        }
        require(providers.isNotEmpty())
    }

    fun models(url: String) = providers[url.catalogKey()].orEmpty()
}

internal suspend fun bundledCatalog() = withContext(Dispatchers.IO) {
    ModelCatalog(Res.readBytes("files/models-dev.tsv").decodeToString())
}

// 每次只展开一个供应商，避免同时保留完整响应和所有模型的 JSON 树。
private object ProviderRows : JsonTransformingSerializer<String>(String.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        val provider = element.jsonObject
        val url = provider["api"]?.jsonPrimitive?.contentOrNull ?: endpoints[provider["id"]?.jsonPrimitive?.content]
        if (url == null || !url.startsWith("https://") || '$' in url) return JsonPrimitive("")
        return JsonPrimitive(rows(url, provider))
    }

    private fun rows(url: String, provider: JsonObject) = buildString {
        val key = url.catalogKey()
        for ((id, value) in provider["models"]?.jsonObject.orEmpty()) {
            val model = value.jsonObject
            val limits = (model["limit"] as? JsonObject).orEmpty()
            val capacity = limits["context"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val modalities = model["modalities"] as? JsonObject
            val input = modalities?.get("input").modelModalities()
            val output = modalities?.get("output").modelModalities()
            if (output == null && (modalities?.get("output") as? JsonArray)?.isNotEmpty() == true) continue
            if (capacity == null && input == null && output == null) continue
            append(key).append('\t').append(id).append('\t').append(capacity?.toString().orEmpty()).append('\t')
            limits["input"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }?.let { append(it) }
            append('\t')
            limits["output"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }?.let { append(it) }
            append("\tt")
            if (model["reasoning"] == JsonPrimitive(true)) append('r')
            for (types in listOf(input, output)) append('\t').append(types.orEmpty().joinToString(",") { it.name.lowercase() })
            appendLine()
        }
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal fun compactCatalog(input: InputStream): String =
    Json.decodeFromStream(MapSerializer(String.serializer(), ProviderRows), input).values.joinToString("")

internal suspend fun downloadCatalog() = withContext(Dispatchers.IO) {
    val request = Request.Builder().url("https://models.dev/api.json").build()
    val data = OkHttpClient().newCall(request).execute().use { response ->
        check(response.isSuccessful)
        compactCatalog(response.body.byteStream())
    }
    ModelCatalog(data) to data
}
