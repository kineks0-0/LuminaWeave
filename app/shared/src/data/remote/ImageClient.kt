package io.github.kineks0_0.luminaweave.data.remote

import io.github.kineks0_0.luminaweave.domain.llm.ChatService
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

internal data class ImageEndpoint(val service: ChatService, val model: String)

internal fun interface ImageClient {
    suspend fun generate(endpoint: ImageEndpoint, prompt: String, images: List<ByteArray>): ByteArray
}

internal object ImageApi : ImageClient {
    override suspend fun generate(endpoint: ImageEndpoint, prompt: String, images: List<ByteArray>) =
        withContext(Dispatchers.IO) {
            val (service, model) = endpoint
            val path = if (images.isEmpty()) "generations" else "edits"
            HttpClient(OkHttp) {
                followRedirects = false
                engine { config { retryOnConnectionFailure(false); readTimeout(5, TimeUnit.MINUTES) } }
            }.use { client ->
                val response = client.post("${service.imageEndpoint}/$path") {
                    if (service.key.isNotBlank()) bearerAuth(service.key)
                    if (images.isEmpty()) {
                        contentType(ContentType.Application.Json)
                        setBody(buildJsonObject { put("model", model); put("prompt", prompt) }.toString())
                    } else {
                        setBody(MultiPartFormDataContent(formData {
                            append("model", model)
                            append("prompt", prompt)
                            images.forEachIndexed { i, image ->
                                // 只上传重新编码的图像，移除 PNG 中的角色卡数据。
                                append(if (images.size > 1) "image[]" else "image", portraitPng(image, ""), Headers.build {
                                    append(HttpHeaders.ContentType, "image/png")
                                    append(HttpHeaders.ContentDisposition, "filename=\"image$i.png\"")
                                })
                            }
                        }))
                    }
                }
                check(response.status.isSuccess()) {
                    when (response.status.value) {
                        401, 403 -> "请检查生图服务密钥和权限"
                        429 -> "生图服务请求过于频繁或额度不足"
                        400, 404, 422 -> if (images.isEmpty()) "请检查生图地址和模型" else "请检查图片编辑接口、参考图数量和模型"
                        else -> "生图请求失败（${response.status.value}）"
                    }
                }
                val data = Json.parseToJsonElement(response.bodyAsText()).jsonObject["data"]?.jsonArray
                    ?.firstOrNull()?.jsonObject ?: error("生图服务未返回图片")
                val base64 = data["b64_json"]?.jsonPrimitive?.contentOrNull
                val bytes = if (!base64.isNullOrBlank()) Base64.decode(base64) else {
                    val url = data["url"]?.jsonPrimitive?.contentOrNull ?: error("无法读取生图结果")
                    check(Url(url).protocol == URLProtocol.HTTPS || serviceUrl(url) != null) { "无效的图片地址" }
                    val download = client.get(url)
                    check(download.status.isSuccess()) { "图片下载失败" }
                    download.bodyAsBytes()
                }
                check(bytes.isNotEmpty() && isReadableImage(bytes)) { "生图服务返回的图片无法读取" }
                bytes
            }
        }
}
