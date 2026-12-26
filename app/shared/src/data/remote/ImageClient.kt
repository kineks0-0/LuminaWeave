package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.ChatService
import io.github.kineks0_0.luminaweave.domain.llm.ServicePreset
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.llm.RequestLog
import io.github.kineks0_0.luminaweave.domain.llm.serviceUrl
import io.github.kineks0_0.luminaweave.platform.portraitPng
import io.github.kineks0_0.luminaweave.platform.isReadableImage
import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64

internal data class ImageEndpoint(val service: ChatService, val model: String, val log: RequestLog? = null)

internal fun interface ImageClient {
    suspend fun generate(endpoint: ImageEndpoint, prompt: String, images: List<ByteArray>): ByteArray
}

internal object ImageApi : ImageClient {
    override suspend fun generate(endpoint: ImageEndpoint, prompt: String, images: List<ByteArray>) =
        withContext(Dispatchers.IO) {
            val purpose = if (images.isEmpty()) "图片生成" else "图片编辑"
            modelRequest(endpoint.log, endpoint.service, endpoint.model, purpose, protocol = ServiceProtocol.Images) { diagnostics ->
                generate(endpoint.service, endpoint.model, prompt, images, diagnostics)
            }
        }

    private suspend fun generate(
        service: ChatService, model: String, prompt: String, images: List<ByteArray>, diagnostics: ReplyDiagnostics?
    ): ByteArray {
        val router = service.preset == ServicePreset.OpenRouter
        val path = if (images.isEmpty() || router) "generations" else "edits"
        val description = buildJsonObject {
            put("model", model)
            put("prompt", prompt)
            if (images.isNotEmpty()) putJsonArray(if (router) "input_references" else if (images.size > 1) "image[]" else "image") {
                for (i in images.indices) add("image$i.png")
            }
        }.toString()
        diagnostics?.imageRequest("images/$path", description)
        var stage = "生图请求"
        var status: Int? = null
        try {
            return HttpClient(OkHttp) {
                followRedirects = false
                engine { config { retryOnConnectionFailure(false); readTimeout(5, TimeUnit.MINUTES) } }
            }.use { client ->
                val response = client.post("${service.imageEndpoint}/$path") {
                    if (service.key.isNotBlank()) bearerAuth(service.key)
                    if (images.isEmpty()) {
                        contentType(ContentType.Application.Json)
                        setBody(description)
                    } else if (router) {
                        contentType(ContentType.Application.Json)
                        stage = "处理参考图"
                        val references = images.map { portraitPng(it, "") }
                        diagnostics?.inputImages?.addAll(references)
                        setBody(openRouterImageRequest(model, prompt, references))
                        stage = "生图请求"
                    } else {
                        setBody(MultiPartFormDataContent(formData {
                            append("model", model)
                            append("prompt", prompt)
                            images.forEachIndexed { i, image ->
                                stage = "处理参考图"
                                // 只上传重新编码的图像，移除 PNG 中的角色卡数据。
                                val png = portraitPng(image, "")
                                diagnostics?.inputImages?.add(png)
                                append(if (images.size > 1) "image[]" else "image", png, Headers.build {
                                    append(HttpHeaders.ContentType, "image/png")
                                    append(HttpHeaders.ContentDisposition, "filename=\"image$i.png\"")
                                })
                            }
                        }))
                        stage = "生图请求"
                    }
                }
                status = response.status.value
                response.checkImageStatus(diagnostics)
                stage = "读取生图响应"
                val raw = response.bodyAsText()
                val json = try {
                    Json.parseToJsonElement(raw).jsonObject
                } catch (e: IllegalArgumentException) {
                    diagnostics?.imageResponse(response.status.value, raw)
                    throw e
                }
                diagnostics?.imageResponse(response.status.value, json.previewBody())
                if (json["error"] != null && json["error"] != JsonNull) error(json.imageError() ?: "服务返回错误")
                val data = json["data"]?.jsonArray?.firstOrNull()?.jsonObject ?: error("生图服务未返回图片")
                val base64 = data["b64_json"]?.jsonPrimitive?.contentOrNull
                val bytes = if (!base64.isNullOrBlank()) {
                    stage = "解码 Base64 图片"
                    Base64.decode(base64)
                } else {
                    val url = data["url"]?.jsonPrimitive?.contentOrNull ?: error("无法读取生图结果")
                    check(Url(url).protocol == URLProtocol.HTTPS || serviceUrl(url) != null) { "无效的图片地址" }
                    stage = "下载图片"
                    status = null
                    val download = client.get(url)
                    status = download.status.value
                    download.checkImageStatus()
                    download.bodyAsBytes()
                }
                stage = "读取图片"
                check(bytes.isNotEmpty() && isReadableImage(bytes)) { "生图服务返回的图片无法读取" }
                diagnostics?.outputImage = bytes
                bytes
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = if (e is IllegalStateException) e.message.orEmpty() else e.toString()
            val detail = if (service.key.isBlank()) reason else reason.replace(service.key, "[已隐藏]")
            throw ImageFailure(stage, status, detail, e)
        }
    }
}

internal class ImageFailure(stage: String, status: Int?, detail: String, cause: Throwable) :
    IllegalStateException("${stage}失败" + (status?.let { "（HTTP $it）" } ?: "") + "\n$detail", cause) {
    val summary = message.orEmpty().substringBefore('\n')
}

private fun JsonObject.imageError(): String? {
    val error = this["error"]
    val message = (error as? JsonObject)?.get("message") ?: this["message"] ?: this["detail"] ?: error
    return (message as? JsonPrimitive)?.contentOrNull
}

private fun JsonObject.previewBody(): String {
    val pictures = this["data"] as? JsonArray ?: return toString()
    return JsonObject(this + ("data" to JsonArray(pictures.map { picture ->
        if (picture !is JsonObject) picture else JsonObject(picture.mapValues { (field, value) ->
            when (field) {
                "b64_json" -> JsonPrimitive("[图片]")
                "url" -> JsonPrimitive("[图片地址已隐藏]")
                else -> value
            }
        })
    }))).toString()
}

private suspend fun HttpResponse.checkImageStatus(diagnostics: ReplyDiagnostics? = null) {
    if (status.isSuccess()) return
    val body = bodyAsText().trim()
    val json = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
    diagnostics?.imageResponse(status.value, json?.previewBody() ?: body)
    error(json?.imageError() ?: body.ifBlank { status.description })
}
